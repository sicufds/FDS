package app.fds.modules

import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** Pure checks for third-party enrollment. Never grants trust or installs a module. */
internal object ModuleKeyPolicy {
    private val id = Regex("fds[.][a-z][a-z0-9-]*([.][a-z][a-z0-9-]*)*")
    private val prefix = BigInteger("3059301306072a8648ce3d020106082a8648ce3d03010703420004", 16).toByteArray()
    private val p = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
    private val b = BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16)

    class Key private constructor(private val der: ByteArray) {
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(der)
            .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
        val keyId = fingerprint.take(48)
        val spkiBase64: String get() = Base64.getEncoder().encodeToString(der)

        /** Signature only. Caller must separately enforce trust, manifest, scope and rollback checks. */
        fun verifiesManifest(raw: ByteArray, signature: ByteArray): Boolean = verifies("FDS-MODULE-V2", raw, signature)

        /** 能跑代码的插件用另一个签名用途，两种包的签名不能互相冒用。 */
        fun verifiesPlugin(raw: ByteArray, signature: ByteArray): Boolean = verifies(PLUGIN, raw, signature)

        private fun verifies(use: String, raw: ByteArray, signature: ByteArray): Boolean {
            if (raw.size !in 1..65536 || signature.size !in 8..72) return false
            return try {
                Signature.getInstance("SHA256withECDSA").run {
                    initVerify(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der)))
                    update("$use\u0000".toByteArray(Charsets.US_ASCII))
                    update(raw)
                    verify(signature)
                }
            } catch (_: Exception) { false }
        }

        companion object {
            fun parse(text: String): Key {
                require(text.length in 1..1024)
                val lines = text.trim(' ', '\r', '\n', '\t').replace("\r\n", "\n").split('\n')
                val body = if (lines.size == 1) lines.single() else {
                    require(lines.first() == "-----BEGIN PUBLIC KEY-----" && lines.last() == "-----END PUBLIC KEY-----")
                    lines.subList(1, lines.lastIndex).also { require(it.none(String::isEmpty)) }.joinToString("")
                }
                require(body.length == 124)
                val bytes = Base64.getDecoder().decode(body)
                require(bytes.size == 91 && bytes.copyOfRange(0, 27).contentEquals(prefix))
                val x = BigInteger(1, bytes.copyOfRange(27, 59))
                val y = BigInteger(1, bytes.copyOfRange(59, 91))
                require(x < p && y < p && (y.pow(2) - x.pow(3) + x * BigInteger.valueOf(3) - b).mod(p).signum() == 0)
                return Key(bytes).also { require(it.spkiBase64 == body) }
            }
        }
    }

    private fun thirdParty(name: String) = name.length in 5..64 && id.matches(name) &&
        name != "fds.official" && !name.startsWith("fds.official.")

    private fun valid(rule: String): Boolean {
        if (rule.length > 64) return false
        val base = rule.removeSuffix(".*")
        return thirdParty(base) && (base == rule || base.length <= 62 && base.count { it == '.' } >= 2)
    }

    private fun covers(rule: String, name: String) =
        if (rule.endsWith(".*")) name.startsWith(rule.dropLast(1)) else rule == name

    private val suffix = Regex("[a-z][a-z0-9-]{0,19}")

    fun phonePrefix(key: Key) = "fds.local.k" + key.fingerprint.take(32)

    const val PLUGIN = "FDS-PLUGIN-V3"

    /** 这个编号是不是由这把钥匙的主人起的。 */
    fun isPhoneId(name: String, key: Key): Boolean = name.startsWith(phonePrefix(key) + ".") && suffix.matches(name.removePrefix(phonePrefix(key) + "."))

    fun phoneId(key: Key, slug: String): String {
        require(suffix.matches(slug))
        return phonePrefix(key) + "." + slug
    }

    private fun bound(name: String, key: Key?, wildcard: Boolean): Boolean {
        if (name == "fds.local") return false
        if (!name.startsWith("fds.local.")) return true
        if (key == null) return false
        val prefix = phonePrefix(key) + "."
        if (!name.startsWith(prefix)) return false
        val tail = name.removePrefix(prefix)
        return (wildcard && tail == "*") || suffix.matches(tail)
    }

    fun allowsContent(rule: String, moduleId: String, key: Key? = null) =
        valid(rule) && thirdParty(moduleId) && covers(rule, moduleId) &&
            bound(rule, key, true) && bound(moduleId, key, false)

    /** Include historical reservations from other signers, even after uninstall/revocation. */
    fun scopes(requested: List<String>, reserved: Collection<String>, key: Key? = null): List<String> {
        require(requested.size in 1..32)
        val copy = requested.toList()
        require(copy.all { valid(it) && bound(it, key, true) } && reserved.all(::valid))
        fun overlaps(a: String, b: String) = covers(a, b) || covers(b, a)
        for ((i, a) in copy.withIndex()) {
            require(reserved.none { overlaps(a, it) } && (0 until i).none { overlaps(a, copy[it]) })
        }
        return java.util.Collections.unmodifiableList(copy)
    }
}

/** One live preview per store. Consume before confirmation and recheck policy at commit. */
internal class ModuleKeyPreviews(private val elapsedMs: () -> Long) {
    private val random = SecureRandom()
    private class Pending(val token: String, val key: ModuleKeyPolicy.Key, val at: Long)
    private var pending: Pending? = null

    @Synchronized fun preview(text: String): Pair<String, String> {
        pending = null
        val key = ModuleKeyPolicy.Key.parse(text)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        pending = Pending(token, key, elapsedMs())
        return token to key.fingerprint
    }

    @Synchronized fun consume(token: String, fingerprint: String): ModuleKeyPolicy.Key? {
        val item = pending ?: return null
        pending = null
        return item.key.takeIf { item.token == token && fingerprint == it.fingerprint &&
            elapsedMs() - item.at in 0L until 120000L }
    }
}
