package ikken.shared

import kotlin.time.Instant
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.serializer

/** A document as far as it could be read: [document] is null when its shape is wrong, and [errors] says why. */
class ParsedDashboard(val document: DashboardDocument?, val errors: List<FieldError>)

/**
 * Reads a document from its JSON tree. A wrong shape (unknown or missing fields, wrong value kinds, unknown enum
 * values) is reported completely and alone, because the rules of [structuralErrors] need the typed document.
 */
fun parseDashboard(element: JsonElement): ParsedDashboard {
    val shapeErrors = shapeErrors(element, DashboardDocument.serializer().descriptor)
    if (shapeErrors.isNotEmpty()) return ParsedDashboard(null, shapeErrors)
    val document = DocumentJson.decodeFromJsonElement(DashboardDocument.serializer(), element)
    return ParsedDashboard(document, structuralErrors(document))
}

/**
 * Every difference between a JSON tree and the shape [descriptor] decodes, each with its path: what a decoder that
 * refuses unknown fields would report one at a time. Also used for the arguments of MCP tools.
 */
fun shapeErrors(element: JsonElement, descriptor: SerialDescriptor): List<FieldError> =
    ShapeChecker().apply { check(element, descriptor, "") }.errors

internal fun childPath(path: String, name: String) = if (path.isEmpty()) name else "$path.$name"

/**
 * Compares a JSON tree with a serial descriptor and collects every difference with its path, where the decoder
 * would stop at the first one. `JsonElement` fields are free-form here.
 */
@OptIn(ExperimentalSerializationApi::class)
private class ShapeChecker {
    val errors = mutableListOf<FieldError>()

    fun check(element: JsonElement, descriptor: SerialDescriptor, path: String) {
        if (descriptor.serialName.startsWith("kotlinx.serialization.json.")) return
        val expected = expectedShape(descriptor)
        if (element is JsonNull) {
            if (!descriptor.isNullable) errors += FieldErrors.wrongType(path, expected)
            return
        }
        when (expected) {
            JsonShape.OBJECT -> {
                if (element !is JsonObject) return wrong(path, expected)
                when (descriptor.kind) {
                    StructureKind.MAP -> element.forEach { (key, value) -> check(value, descriptor.getElementDescriptor(1), childPath(path, key)) }
                    PolymorphicKind.SEALED -> checkSealed(element, descriptor, path)
                    else -> checkFields(element, descriptor, path, discriminator = null)
                }
            }
            JsonShape.LIST -> {
                if (element !is JsonArray) return wrong(path, expected)
                element.forEachIndexed { index, item -> check(item, descriptor.getElementDescriptor(0), "$path[$index]") }
            }
            else -> {
                val primitive = element as? JsonPrimitive ?: return wrong(path, expected)
                val text = primitive.content.takeIf { primitive.isString }
                val unquoted = primitive.takeUnless { it.isString }
                val matches = when (expected) {
                    JsonShape.STRING -> text != null
                    JsonShape.DATETIME -> text?.let(Instant::parseOrNull) != null
                    JsonShape.INTEGER -> unquoted?.longOrNull?.let { it in Int.MIN_VALUE..Int.MAX_VALUE } == true
                    JsonShape.NUMBER -> unquoted?.doubleOrNull?.isFinite() == true
                    else -> unquoted?.booleanOrNull != null
                }
                when {
                    !matches -> wrong(path, expected)
                    descriptor.kind == SerialKind.ENUM && text !in descriptor.elementNames ->
                        errors += FieldErrors.invalidValue(path, descriptor.elementNames.toList())
                }
            }
        }
    }

    private fun checkFields(element: JsonObject, descriptor: SerialDescriptor, path: String, discriminator: String?) {
        val names = descriptor.elementNames.toList()
        for (key in element.keys) {
            if (key != discriminator && key !in names) {
                errors += FieldErrors.unknownField(childPath(path, key), listOfNotNull(discriminator) + names)
            }
        }
        names.forEachIndexed { index, name ->
            val value = element[name]
            when {
                value != null -> check(value, descriptor.getElementDescriptor(index), childPath(path, name))
                !descriptor.isElementOptional(index) -> errors += FieldErrors.required(childPath(path, name))
            }
        }
    }

    /** A sealed descriptor has the elements `type` and `value`; the elements of `value` are the subclasses. */
    private fun checkSealed(element: JsonObject, descriptor: SerialDescriptor, path: String) {
        val subclasses = descriptor.getElementDescriptor(1)
        val typePath = childPath(path, DISCRIMINATOR)
        val type = element[DISCRIMINATOR]
        if (type == null) {
            errors += FieldErrors.required(typePath)
            return
        }
        val index = (type as? JsonPrimitive)?.takeIf { it.isString }?.let { subclasses.getElementIndex(it.content) }
        if (index == null || index < 0) {
            errors += FieldErrors.invalidValue(typePath, subclasses.elementNames.toList())
            return
        }
        checkFields(element, subclasses.getElementDescriptor(index), path, DISCRIMINATOR)
    }

    private fun wrong(path: String, expected: JsonShape) {
        errors += FieldErrors.wrongType(path, expected)
    }

    private fun expectedShape(descriptor: SerialDescriptor): JsonShape = when (descriptor.kind) {
        StructureKind.LIST -> JsonShape.LIST
        PrimitiveKind.STRING ->
            if (descriptor.serialName.removeSuffix("?") == INSTANT) JsonShape.DATETIME else JsonShape.STRING
        SerialKind.ENUM -> JsonShape.STRING
        PrimitiveKind.INT -> JsonShape.INTEGER
        PrimitiveKind.DOUBLE -> JsonShape.NUMBER
        PrimitiveKind.BOOLEAN -> JsonShape.BOOLEAN
        else -> JsonShape.OBJECT
    }

    private companion object {
        /** `classDiscriminator` of [DocumentJson] (the kotlinx.serialization default). */
        const val DISCRIMINATOR = "type"
        val INSTANT = serializer<Instant>().descriptor.serialName
    }
}
