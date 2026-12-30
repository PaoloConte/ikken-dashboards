package ikken.mcp

import ikken.core.auth.AuditLog
import ikken.core.auth.CoreError
import ikken.core.auth.McpCaller
import ikken.core.auth.User
import ikken.shared.DocumentJson
import ikken.shared.ErrorKind
import ikken.shared.shapeErrors
import io.modelcontextprotocol.kotlin.sdk.types.CallToolResult
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import io.modelcontextprotocol.kotlin.sdk.types.Tool
import io.modelcontextprotocol.kotlin.sdk.types.ToolAnnotations
import io.modelcontextprotocol.kotlin.sdk.types.ToolSchema
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getErrorOrNull
import io.paoloconte.itsok.getOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.slf4j.LoggerFactory

/**
 * One tool of contract 05: both of its JSON Schemas come from the descriptors of [input] and [output], and [run]
 * only calls `core`. [audit] is set exactly for the tools that change something: it gives the fields of their audit
 * line, from the arguments and — after a success — the result. [limited] tools execute queries and count against the
 * per-token cap (ADR 0018).
 */
internal class McpTool<I, O>(
    val name: String,
    val description: String,
    val input: KSerializer<I>,
    val output: KSerializer<O>,
    val audit: ((I, O?) -> List<Pair<String, Any?>>)? = null,
    val limited: Boolean = false,
    val run: suspend (User, I) -> Result<O, CoreError>,
) {
    /**
     * What `tools/list` tells about the tool. Nothing here is destructive: dashboards are versioned and deletes are soft.
     * Lazy, as is [inputSchema]: the chat makes tools per request and needs the schemas of those it offers only.
     */
    val definition by lazy {
        Tool(
            name = name,
            inputSchema = JsonSchema.of(input.descriptor).toToolSchema(),
            description = description,
            outputSchema = JsonSchema.of(output.descriptor).toToolSchema(),
            annotations = ToolAnnotations(readOnlyHint = audit == null, destructiveHint = false),
        )
    }

    /** The input schema as one JSON Schema document, for the chat's LLM (ADR 0021). */
    val inputSchema: JsonObject by lazy { JsonSchema.of(input.descriptor).toJson() }

    private fun JsonSchema.toToolSchema() = ToolSchema(properties = properties, required = required, defs = defs.takeIf { it.isNotEmpty() })
}

/**
 * Runs tools (contract 05 §2): the arguments are checked against the shape [McpTool.input] decodes — the SDK
 * validates nothing — and a result is `structuredContent` plus the same JSON as text. An error is `isError` with
 * `{ kind, message, details }` as JSON text only: clients may check `structuredContent` against the output schema.
 * No exception reaches the SDK, which would send its message to the client.
 */
internal class ToolRunner(private val audit: AuditLog, private val cap: ConcurrencyCap) {
    private val logger = LoggerFactory.getLogger(ToolRunner::class.java)

    suspend fun <I, O> call(tool: McpTool<I, O>, caller: McpCaller, arguments: JsonObject?): CallToolResult =
        try {
            val json = (arguments ?: JsonObject(emptyMap())).withParsedJsonStrings(tool.input.descriptor)
            val shapeErrors = shapeErrors(json, tool.input.descriptor)
            if (shapeErrors.isNotEmpty()) {
                failure(CoreError.Invalid(shapeErrors).toToolError())
            } else {
                val input = DocumentJson.decodeFromJsonElement(tool.input, json)
                val ran = if (tool.limited) cap.limit(caller.tokenId) { tool.run(caller.user, input) } else tool.run(caller.user, input)
                val error = if (ran == null) BUSY else ran.getErrorOrNull()?.toToolError()
                tool.audit?.let { fields ->
                    audit.record("mcp_mutation", "user_id" to caller.user.id, "tool" to tool.name, *fields(input, ran?.getOrNull()).toTypedArray(), "error" to error?.kind)
                }
                if (error != null) failure(error) else success(DocumentJson.encodeToJsonElement(tool.output, ran!!.getOrNull()!!).jsonObject)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Tool ${tool.name} failed", e)
            failure(ToolError(ErrorKind.INTERNAL, "Internal error in the Ikken server; the call may be retried, the server log has the details."))
        }

    /**
     * Some models write a free-form JSON argument (a document, a panel, the filters) as a string holding the JSON —
     * seen with a real model behind OpenRouter, which then gave up (M13). Such a string is read as the object or
     * array it holds; any other string stays what it is.
     */
    private fun JsonObject.withParsedJsonStrings(descriptor: SerialDescriptor): JsonObject = JsonObject(
        mapValues { (name, value) ->
            val index = descriptor.getElementIndex(name)
            val freeForm = index >= 0 && descriptor.getElementDescriptor(index).serialName.startsWith("kotlinx.serialization.json.JsonElement")
            val text = (value as? JsonPrimitive)?.takeIf { freeForm && it.isString }?.content?.trim()
            if (text == null || !(text.startsWith("{") || text.startsWith("["))) return@mapValues value
            try {
                Json.parseToJsonElement(text)
            } catch (_: SerializationException) {
                value
            }
        },
    )

    private fun success(result: JsonObject) = CallToolResult(content = listOf(TextContent(result.toString())), structuredContent = result)

    private fun failure(error: ToolError) = CallToolResult(content = listOf(TextContent(error.toJsonText())), isError = true)

    private companion object {
        val BUSY = ToolError(
            ErrorKind.TOO_MANY_CONCURRENT_QUERIES,
            "This API token already has $MAX_CONCURRENT_QUERIES run_query / render_dashboard / preview_alert_condition calls in progress. Nothing was run: wait for one of them to finish, then repeat this call.",
        )
    }
}

/** The JSON text a failed call answers with (contract 05 §2). */
internal fun ToolError.toJsonText(): String = DocumentJson.encodeToString(ToolError.serializer(), this)
