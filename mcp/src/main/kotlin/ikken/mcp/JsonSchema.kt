package ikken.mcp

import ikken.shared.Description
import kotlin.time.Instant
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.serializer

/**
 * A JSON Schema (draft 2020-12) of the JSON a serial descriptor decodes, so that schemas cannot drift from the code
 * (contract 05 §4). [properties] and [required] are those of the root class; every other class is one entry of
 * [defs], referenced by `$ref`. Objects refuse unknown fields, like the decoders. `null` is not part of the schema:
 * optional fields are left out.
 */
internal class JsonSchema(val properties: JsonObject, val required: List<String>, val defs: JsonObject) {
    /** The whole schema as one document. */
    fun toJson(): JsonObject = buildJsonObject {
        put("\$schema", "https://json-schema.org/draft/2020-12/schema")
        put("type", "object")
        put("properties", properties)
        put("required", JsonArray(required.map(::JsonPrimitive)))
        put("additionalProperties", false)
        if (defs.isNotEmpty()) put("\$defs", defs)
    }

    companion object {
        fun of(descriptor: SerialDescriptor): JsonSchema {
            val generator = Generator()
            val root = generator.fields(descriptor, discriminator = null)
            return JsonSchema(root.getValue("properties") as JsonObject, generator.required(descriptor), JsonObject(generator.defs))
        }
    }
}

@OptIn(ExperimentalSerializationApi::class)
private class Generator {
    val defs = LinkedHashMap<String, JsonElement>()

    fun required(descriptor: SerialDescriptor): List<String> =
        descriptor.elementNames.filterIndexed { index, _ -> !descriptor.isElementOptional(index) }

    /** The schema of one value; classes become a `$ref` to their entry in [defs]. */
    fun value(descriptor: SerialDescriptor): JsonObject {
        val name = descriptor.serialName.removeSuffix("?")
        return when {
            name == JSON_OBJECT -> type("object")
            name.startsWith(JSON_PACKAGE) -> JsonObject(emptyMap())
            // `format` alone is an annotation that validators may ignore; the pattern is what refuses "yesterday".
            name == INSTANT -> JsonObject(type("string") + ("format" to JsonPrimitive("date-time")) + ("pattern" to JsonPrimitive(INSTANT_PATTERN)))
            else -> when (descriptor.kind) {
                PrimitiveKind.STRING, PrimitiveKind.CHAR -> type("string")
                PrimitiveKind.BOOLEAN -> type("boolean")
                PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE -> type("number")
                is PrimitiveKind -> type("integer")
                SerialKind.ENUM -> JsonObject(type("string") + ("enum" to JsonArray(descriptor.elementNames.map(::JsonPrimitive))))
                StructureKind.LIST -> JsonObject(type("array") + ("items" to value(descriptor.getElementDescriptor(0))))
                StructureKind.MAP -> JsonObject(type("object") + ("additionalProperties" to value(descriptor.getElementDescriptor(1))))
                StructureKind.CLASS, StructureKind.OBJECT -> reference(name) { fields(descriptor, discriminator = null) }
                PolymorphicKind.SEALED -> reference(name) { sealed(descriptor) }
                else -> error("No JSON Schema for ${descriptor.serialName} (${descriptor.kind})")
            }
        }
    }

    fun fields(descriptor: SerialDescriptor, discriminator: String?): JsonObject = buildJsonObject {
        description(descriptor.annotations)?.let { put("description", it) }
        put("type", "object")
        put("properties", buildJsonObject {
            if (discriminator != null) put(DISCRIMINATOR, buildJsonObject { put("const", discriminator) })
            descriptor.elementNames.forEachIndexed { index, name ->
                val described = description(descriptor.getElementAnnotations(index))
                val schema = value(descriptor.getElementDescriptor(index))
                put(name, if (described == null) schema else JsonObject(mapOf("description" to JsonPrimitive(described)) + schema))
            }
        })
        put("required", JsonArray((listOfNotNull(discriminator?.let { DISCRIMINATOR }) + required(descriptor)).map(::JsonPrimitive)))
        put("additionalProperties", false)
    }

    /** A sealed descriptor has the elements `type` and `value`; the elements of `value` are the subclasses. */
    private fun sealed(descriptor: SerialDescriptor): JsonObject = buildJsonObject {
        description(descriptor.annotations)?.let { put("description", it) }
        put("oneOf", JsonArray(descriptor.getElementDescriptor(1).elementDescriptors.map { fields(it, discriminator = it.serialName) }))
    }

    private inline fun reference(serialName: String, schema: () -> JsonObject): JsonObject {
        val name = serialName.substringAfterLast('.')
        if (name !in defs) {
            // Reserved before it is built: a class that contains itself must find its own entry.
            defs[name] = JsonObject(emptyMap())
            defs[name] = schema()
        }
        return JsonObject(mapOf("\$ref" to JsonPrimitive("#/\$defs/$name")))
    }

    private fun description(annotations: List<Annotation>) = annotations.filterIsInstance<Description>().firstOrNull()?.text

    private fun type(name: String) = JsonObject(mapOf("type" to JsonPrimitive(name)))

    private companion object {
        /** `classDiscriminator` of the JSON formats in use (the kotlinx.serialization default). */
        const val DISCRIMINATOR = "type"
        const val JSON_PACKAGE = "kotlinx.serialization.json."
        const val JSON_OBJECT = "${JSON_PACKAGE}JsonObject"
        const val INSTANT_PATTERN = """^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?(Z|[+-]\d{2}:\d{2})$"""
        val INSTANT = serializer<Instant>().descriptor.serialName
    }
}
