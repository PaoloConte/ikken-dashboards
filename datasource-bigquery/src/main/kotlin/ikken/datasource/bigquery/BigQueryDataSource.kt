package ikken.datasource.bigquery

import ikken.core.auth.CoreError
import ikken.core.auth.QueryError
import ikken.core.datasource.BoundQuery
import ikken.core.datasource.DataSource
import ikken.core.datasource.Guards
import ikken.core.datasource.IdentifierValue
import ikken.core.datasource.SqlSyntax
import ikken.shared.ColumnInfo
import ikken.shared.ConnectionReport
import ikken.shared.QueryColumn
import ikken.shared.QueryResult
import ikken.shared.SchemaInfo
import ikken.shared.TableDetails
import ikken.shared.TableInfo
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import io.paoloconte.itsok.getOrElse
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The project of one service account (ADR 0038, contract 04 §5b): queries are jobs run and billed there. */
internal class BigQueryDataSource(private val client: BigQueryClient) : DataSource {
    override val syntax = SqlSyntax(
        backslashEscapes = true, backtickIdentifiers = true, hashComments = true, slashSlashComments = false, googleSql = true,
    )

    override val writer = BigQuerySqlWriter

    override suspend fun test(): Result<ConnectionReport, CoreError> = withTimeoutOrNull(CALL_TIMEOUT) {
        statementType(request("SELECT 1")).getOrElse { return@withTimeoutOrNull it }
        // TODO(ADR 0038, open question 1): whether the service account can write is not checked. `false` only means
        //  that no check was made, so no "this user can write" warning is shown; it is not a finding.
        Ok(ConnectionReport(serverVersion = "BigQuery API v2, project ${client.projectId}", writeCapable = false))
    } ?: QueryError.Timeout

    override suspend fun execute(query: BoundQuery, guards: Guards): Result<QueryResult, CoreError> {
        val started = TimeSource.Monotonic.markNow()
        val sql = query.render { placeholder, value ->
            if (value is IdentifierValue) writer.quoteIdentifier(value.value)
            else value.emptyText() ?: "@${parameterName(placeholder.name)}"
        }
        val parameters = JsonArray(
            query.bindings.filterValues { it !is IdentifierValue && it.emptyText() == null }.map { (name, value) -> value.parameter(name) },
        )
        val request = request(sql, parameters)
        // withTimeoutOrNull, not withTimeout: a timeout of the caller's own is not this one and must go on as a cancellation.
        return withTimeoutOrNull(guards.timeout) {
            val type = statementType(request).getOrElse { return@withTimeoutOrNull it }
            if (type != "SELECT") return@withTimeoutOrNull QueryError.ReadOnlyViolation("Only a SELECT may run, not ${type ?: "a statement of unknown type"}")
            run(request, guards).getOrElse { return@withTimeoutOrNull it }
                .let { Ok(it.copy(durationMs = started.elapsedNow().inWholeMilliseconds)) }
        } ?: QueryError.Timeout
    }

    /**
     * BigQuery has no read-only mode for a query, so what the statement is comes from BigQuery itself, by a dry run:
     * it runs nothing and is not billed.
     */
    private suspend fun statementType(request: JsonObject): Result<String?, CoreError> {
        val answer = client.post("queries", JsonObject(request + buildJsonObject { put("dryRun", true) })).getOrElse { return it }
        return Ok(answer["statementType"]?.jsonPrimitive?.contentOrNull)
    }

    private suspend fun run(request: JsonObject, guards: Guards): Result<QueryResult, CoreError> {
        var job: Job? = null
        var complete = false
        val rowsWanted = guards.rowLimit + 1
        try {
            var answer = client.post(
                "queries",
                JsonObject(
                    request + buildJsonObject {
                        put("maxResults", rowsWanted)
                        // Answers soon, with the job to cancel if the query is given up, rather than when it has ended.
                        put("timeoutMs", FIRST_ANSWER.inWholeMilliseconds)
                        // Best effort, and after the client's own: for a job that could not be cancelled.
                        put("jobTimeoutMs", (guards.timeout + JOB_TIMEOUT_MARGIN).inWholeMilliseconds.toString())
                    },
                ),
            ).getOrElse { return it }
            job = Job.of(answer)
            while (answer["jobComplete"]?.jsonPrimitive?.booleanOrNull != true) {
                answer = results(job ?: return NO_JOB, rowsWanted, page = null).getOrElse { return it }
            }
            complete = true
            val fields = Field.fieldsOf(answer["schema"]?.jsonObject)
            val rows = ArrayList<List<JsonElement>>()
            while (true) {
                answer["rows"]?.jsonArray.orEmpty().forEach { row ->
                    val cells = row.jsonObject.getValue("f").jsonArray
                    rows += fields.mapIndexed { index, field -> field.cell(cells[index].jsonObject["v"]) }
                }
                val page = answer["pageToken"]?.jsonPrimitive?.contentOrNull ?: break
                if (rows.size >= rowsWanted) break
                answer = results(job ?: return NO_JOB, rowsWanted - rows.size, page).getOrElse { return it }
            }
            return Ok(
                QueryResult(fields.map { QueryColumn(it.name, it.columnType) }, rows.take(guards.rowLimit), rows.size > guards.rowLimit, 0),
            )
        } finally {
            val abandoned = job.takeIf { !complete }
            if (abandoned != null) withContext(NonCancellable) { withTimeoutOrNull(CANCEL_TIMEOUT) { cancel(abandoned) } }
        }
    }

    private suspend fun results(job: Job, maxResults: Int, page: String?) = client.get(
        "queries/${BigQueryClient.encode(job.id)}",
        buildMap {
            put("maxResults", maxResults.toString())
            put("formatOptions.useInt64Timestamp", "true")
            put("timeoutMs", POLL.inWholeMilliseconds.toString())
            job.location?.let { put("location", it) }
            page?.let { put("pageToken", it) }
        },
    )

    private suspend fun cancel(job: Job) =
        client.post("jobs/${BigQueryClient.encode(job.id)}/cancel", parameters = job.location?.let { mapOf("location" to it) }.orEmpty())

    private class Job(val id: String, val location: String?) {
        companion object {
            fun of(answer: JsonObject): Job? {
                val reference = answer["jobReference"] as? JsonObject ?: return null
                val id = reference["jobId"]?.jsonPrimitive?.contentOrNull ?: return null
                return Job(id, reference["location"]?.jsonPrimitive?.contentOrNull)
            }
        }
    }

    private fun request(sql: String, parameters: JsonArray = JsonArray(emptyList())) = buildJsonObject {
        put("query", sql)
        put("useLegacySql", false)
        putJsonObject("formatOptions") { put("useInt64Timestamp", true) }
        if (parameters.isNotEmpty()) {
            put("parameterMode", "NAMED")
            put("queryParameters", parameters)
        }
    }

    override fun inline(query: BoundQuery, keep: Set<String>): String =
        query.render { placeholder, value ->
            when {
                placeholder.name in keep -> "{{${placeholder.name}}}"
                value is IdentifierValue -> writer.quoteIdentifier(value.value)
                else -> value.literal()
            }
        }

    override suspend fun listSchemas(): Result<List<SchemaInfo>, CoreError> = introspect {
        val datasets = pages("datasets", "datasets").getOrElse { return@introspect it }
        Ok(datasets.map { SchemaInfo(it.reference("datasetReference", "datasetId")) })
    }

    override suspend fun listTables(schema: String): Result<List<TableInfo>, CoreError> = introspect {
        val tables = pages("datasets/${BigQueryClient.encode(schema)}/tables", "tables").getOrElse { return@introspect it }
        Ok(tables.map { TableInfo(it.reference("tableReference", "tableId"), it["type"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()) })
    }

    override suspend fun describeTable(schema: String, table: String): Result<TableDetails, CoreError> = introspect {
        val json = client.get("datasets/${BigQueryClient.encode(schema)}/tables/${BigQueryClient.encode(table)}")
            .getOrElse { return@introspect it }
        fun named(outer: String, field: String = "field") = (json[outer] as? JsonObject)?.get(field)?.jsonPrimitive?.contentOrNull
        val partition = setOfNotNull(named("timePartitioning"), named("rangePartitioning"))
        val clustering = (json["clustering"] as? JsonObject)?.get("fields")?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
        val columns = Field.fieldsOf(json["schema"] as? JsonObject).map {
            ColumnInfo(
                name = it.name,
                nativeType = it.nativeType,
                type = it.columnType,
                nullable = it.mode == "NULLABLE",
                comment = it.description?.ifEmpty { null },
                keyHints = listOfNotNull("sorting_key".takeIf { _ -> it.name in clustering }, "partition_key".takeIf { _ -> it.name in partition }),
            )
        }
        Ok(TableDetails(columns, json["description"]?.jsonPrimitive?.contentOrNull?.ifEmpty { null }))
    }

    private suspend fun <T> introspect(block: suspend () -> Result<T, CoreError>): Result<T, CoreError> =
        withTimeoutOrNull(CALL_TIMEOUT) { block() } ?: QueryError.Timeout

    /** Every item of [list] in all the pages of a listing. */
    private suspend fun pages(path: String, list: String): Result<List<JsonObject>, CoreError> {
        val items = ArrayList<JsonObject>()
        var page: String? = null
        do {
            val answer = client.get(path, mapOf("maxResults" to PAGE) + page?.let { mapOf("pageToken" to it) }.orEmpty()).getOrElse { return it }
            items += answer[list]?.jsonArray.orEmpty().map { it.jsonObject }
            page = answer["nextPageToken"]?.jsonPrimitive?.contentOrNull
        } while (page != null)
        return Ok(items)
    }

    private fun JsonObject.reference(outer: String, name: String) = getValue(outer).jsonObject.getValue(name).jsonPrimitive.content

    override fun close() = client.close()

    private companion object {
        /** Of a listing: a dataset may hold thousands of tables, which the default page makes dozens of calls. */
        const val PAGE = "1000"
        val CALL_TIMEOUT = 15.seconds
        val FIRST_ANSWER = 1.seconds
        val POLL = 10.seconds
        val JOB_TIMEOUT_MARGIN = 5.seconds
        val CANCEL_TIMEOUT = 5.seconds
        val NO_JOB = QueryError.DatabaseError("BigQuery did not name the job of the query")
    }
}
