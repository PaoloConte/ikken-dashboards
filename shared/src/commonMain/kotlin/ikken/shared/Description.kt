package ikken.shared

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialInfo

/**
 * The `description` of a class or a field in the JSON Schemas generated from the serial descriptors (contract 05 §4).
 * It is read by LLMs writing the JSON: say what a schema cannot — units, formats, rules between fields, an example.
 */
@OptIn(ExperimentalSerializationApi::class)
@SerialInfo
@Target(AnnotationTarget.PROPERTY, AnnotationTarget.CLASS)
annotation class Description(val text: String)
