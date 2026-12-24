package app.fds.modules

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class ModuleKeyPolicyTest {
    private fun generate(curve: String = "secp256r1") = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec(curve))
        generateKeyPair()
    }
    private val pair = generate()
    private fun encode(b: ByteArray) = Base64.getEncoder().encodeToString(b)
    private val body = encode(pair.public.encoded)
    private fun rejects(block: () -> Unit) {
        try { block(); fail("expected rejection") } catch (_: IllegalArgumentException) {}
    }

    @Test fun pemAndDerIdentity() {
        val pem = "-----BEGIN PUBLIC KEY-----\r\n" + body.chunked(64).joinToString("\r\n") + "\r\n-----END PUBLIC KEY-----"
        val key = ModuleKeyPolicy.Key.parse(pem)
        assertEquals(body, key.spkiBase64)
        assertEquals(64, key.fingerprint.length)
        assertEquals(key.fingerprint.take(48), ModuleKeyPolicy.Key.parse(body).keyId)
        rejects { ModuleKeyPolicy.Key.parse(pem + "\n" + pem) }
        rejects { ModuleKeyPolicy.Key.parse(encode(generate("secp384r1").public.encoded)) }
        rejects { ModuleKeyPolicy.Key.parse(encode(pair.public.encoded.apply { fill(0, 27) })) }
        rejects { ModuleKeyPolicy.Key.parse(encode(pair.public.encoded.apply { this[26] = 2 })) }
        rejects { ModuleKeyPolicy.Key.parse(body.dropLast(2)) }
    }

    @Test fun separatedSignatures() {
        val key = ModuleKeyPolicy.Key.parse(body)
        val raw = "{}".toByteArray()
        fun sign(domain: String) = Signature.getInstance("SHA256withECDSA").run {
            initSign(pair.private)
            update(domain.toByteArray())
            update(raw)
            sign()
        }
        val sig = sign("FDS-MODULE-V2\u0000")
        assertTrue(key.verifiesManifest(raw, sig))
        assertFalse(key.verifiesManifest(raw + 10.toByte(), sig))
        assertFalse(key.verifiesManifest(raw, sign("FDS-CATALOG-V2\u0000")))
        assertFalse(key.verifiesManifest(raw, ByteArray(72)))
        assertFalse(ModuleKeyPolicy.Key.parse(encode(generate().public.encoded)).verifiesManifest(raw, sig))
    }

    @Test fun previewBinding() {
        var now = 5L
        val previews = ModuleKeyPreviews { now }
        val (t, h) = previews.preview(body)
        assertEquals(h, previews.consume(t, h)?.fingerprint)
        assertNull(previews.consume(t, h))
        assertNull(previews.consume(previews.preview(body).first, h.reversed() + "0"))
        val next = previews.preview(body)
        now += 120000
        assertNull(previews.consume(next.first, h))
        val old = previews.preview(body)
        previews.preview(body)
        assertNull(previews.consume(old.first, h))
        val last = previews.preview(body)
        rejects { previews.preview("bad") }
        assertNull(previews.consume(last.first, h))
    }

    @Test fun namespace() {
        val rule = "fds.alice.game.*"
        with(ModuleKeyPolicy) {
            assertTrue(allowsContent(rule, "fds.alice.game.a"))
            assertFalse(allowsContent(rule, "fds.alice.game"))
            assertFalse(allowsContent(rule, "fds.alice.games.a"))
            assertFalse(allowsContent(rule, "fds.alice.game.*"))
            for (bad in listOf("fds.alice.*", "fds.official", "fds.official.game.*", "fds.A", "fds.a\n", "fds.a..b")) {
                rejects { scopes(listOf(bad), emptyList()) }
            }
            rejects { scopes(List(33) { "fds.a$it" }, emptyList()) }
            rejects { scopes(listOf(rule, rule), emptyList()) }
            rejects { scopes(listOf(rule), listOf("fds.alice.game.a")) }
            rejects { scopes(listOf("fds.alice.game.a.*"), listOf(rule)) }
            rejects { scopes(listOf("fds.alice.game.a"), listOf(rule)) }
            val original = mutableListOf(rule)
            val snapshot = scopes(original, listOf("fds.alice.games.*"))
            original.clear()
            assertEquals(listOf(rule), snapshot)
        }
    }
}
