package app.fds.relay

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * Strict, bounded application/x-www-form-urlencoded decoder for the experimental
 * OAuth endpoints. The transport must enforce method, media type, byte limit,
 * origin and TLS independently. No URL redirects or HTTP listener are provided.
 */
internal object LocalOAuthForm {
    private const val MAX_BYTES = 16_384
    private val NAME = Regex("[a-z_]{1,40}")
    private val AUTH = setOf("response_type", "client_id", "redirect_uri", "resource",
        "scope", "code_challenge", "code_challenge_method", "state")
    private val EXCHANGE = setOf("grant_type", "code", "client_id", "redirect_uri",
        "resource", "code_verifier")

    fun begin(gate: LocalOAuthGate, form: ByteArray): LocalOAuthGate.Review? =
        authorizationRequest(form)?.let { gate.begin(it) }

    fun beginForDelivery(gate: LocalOAuthGate, form: ByteArray): LocalOAuthGate.DeliveryTicket? =
        authorizationRequest(form)?.let { gate.beginForDelivery(it) }

    private fun authorizationRequest(form: ByteArray): LocalOAuthGate.Request? {
        val fields = parse(form, AUTH) ?: return null
        if (fields["response_type"] != "code") return null
        return LocalOAuthGate.Request(fields.getValue("client_id"),
            fields.getValue("redirect_uri"), fields.getValue("resource"),
            fields.getValue("scope"), fields.getValue("code_challenge"),
            fields.getValue("code_challenge_method"), fields.getValue("state"))
    }

    fun exchange(gate: LocalOAuthGate, form: ByteArray): LocalOAuthGate.Token? {
        val fields = parse(form, EXCHANGE) ?: return null
        if (fields["grant_type"] != "authorization_code") return null
        return gate.exchange(fields.getValue("code"), fields.getValue("client_id"),
            fields.getValue("redirect_uri"), fields.getValue("resource"),
            fields.getValue("code_verifier"))
    }

    private fun parse(form: ByteArray, expected: Set<String>): Map<String, String>? {
        if (form.isEmpty() || form.size > MAX_BYTES) return null
        val snapshot = form.copyOf()
        if (snapshot.any { it.toInt() !in 33..126 }) return null
        val raw = String(snapshot, Charsets.US_ASCII)
        val fields = raw.split('&')
        if (fields.size != expected.size) return null
        val result = mutableMapOf<String, String>()
        for (field in fields) {
            val at = field.indexOf('=')
            if (at <= 0) return null
            val name = decode(field.substring(0, at)) ?: return null
            val value = decode(field.substring(at + 1)) ?: return null
            if (!NAME.matches(name) || name !in expected || value.isEmpty() ||
                value.length > 2048 || result.containsKey(name)) return null
            result[name] = value
        }
        return result.takeIf { it.keys == expected }
    }

    private fun decode(raw: String): String? {
        val out = ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            when (val c = raw[i++]) {
                '+' -> out.write(32)
                '%' -> {
                    if (i + 1 >= raw.length) return null
                    val hi = raw[i++].digitToIntOrNull(16) ?: return null
                    val lo = raw[i++].digitToIntOrNull(16) ?: return null
                    out.write(hi * 16 + lo)
                }
                else -> out.write(c.code)
            }
        }
        return try {
            val decoded = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(out.toByteArray())).toString()
            if (decoded.any { it.code < 32 || it.code == 127 }) null else decoded
        } catch (_: Exception) { null }
    }
}
