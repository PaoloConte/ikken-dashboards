package ikken.datasource.bigquery

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * A service account's key file. Its own `token_uri` is not read: the key would be used wherever the file says, and the
 * file is whatever was pasted.
 */
internal class ServiceAccountKey(val projectId: String, private val email: String, private val keyId: String?, private val key: PrivateKey) {
    /** The signed assertion of Google's JWT bearer flow, for a token of [scope] from [audience]. */
    fun assertion(scope: String, audience: String, now: Instant): String {
        val header = buildJson("alg" to "RS256", "typ" to "JWT", "kid" to keyId)
        val claims = """{"iss":${quoted(email)},"scope":${quoted(scope)},"aud":${quoted(audience)},""" +
            """"iat":${now.epochSeconds},"exp":${(now + 1.hours).epochSeconds}}"""
        val signed = "${encode(header.toByteArray())}.${encode(claims.toByteArray())}"
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(key)
            update(signed.toByteArray())
            sign()
        }
        return "$signed.${encode(signature)}"
    }

    companion object {
        /** Null when [text] is not a service account's key file. */
        fun parse(text: String): ServiceAccountKey? {
            val json = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
            fun field(name: String) = runCatching { json[name]?.jsonPrimitive?.contentOrNull }.getOrNull()?.takeIf { it.isNotBlank() }
            if (field("type") != "service_account") return null
            val pem = field("private_key") ?: return null
            val key = runCatching {
                val der = Base64.getMimeDecoder().decode(pem.lines().filterNot { it.startsWith("-----") }.joinToString(""))
                KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(der))
            }.getOrNull() ?: return null
            return ServiceAccountKey(field("project_id") ?: return null, field("client_email") ?: return null, field("private_key_id"), key)
        }

        private fun buildJson(vararg fields: Pair<String, String?>) =
            fields.filter { it.second != null }.joinToString(",", "{", "}") { (name, value) -> "${quoted(name)}:${quoted(value!!)}" }

        private fun quoted(text: String) = kotlinx.serialization.json.JsonPrimitive(text).toString()
        private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
