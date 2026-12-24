package app.fds.launcher

import java.security.SecureRandom
import java.security.Signature
import org.junit.Assert.*
import org.junit.Test

class LauncherTest {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun bytes(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private val a = "adb pair client\u0000".toByteArray(); private val b = "adb pair server\u0000".toByteArray()

    /** 固定的一组数，由另一份实现（spake2-java 3.0.0）算出来。 */
    @Test fun pairingMathMatchesAnotherImplementation() {
        val seed = object : SecureRandom() { override fun nextBytes(x: ByteArray) { for (k in x.indices) x[k] = (k * 3).toByte() } }
        val s = Spake2(true, a, b, ByteArray(70) { (it * 7).toByte() }, seed)
        assertEquals("a06272589ec6364f2eb4bf97f3c427e2b14246b782ec58901dec5b245f9a634a", hex(s.message))
        assertEquals("afdf3cd0385f91693e9a7a9db2f3efe27b224001fce3d2489d04919d4a4d06e7660f2acb7f249573b125966476e40b1710d01db9eecf3a146b28655ee2502558", hex(s.finish(bytes("3bef9b08a09635172b789b75f4da3eea23e90ab2a500fccbec554026a23bcc5b"))))
        assertThrows(IllegalStateException::class.java) { s.finish(ByteArray(32)) }
    }

    @Test fun bothSidesAgreeOnlyWithTheSameCode() {
        fun talk(x: String, y: String): Boolean { val c = Spake2(true, a, b, x.toByteArray()); val s = Spake2(false, b, a, y.toByteArray()); return c.finish(s.message).contentEquals(s.finish(c.message)) }
        assertTrue(talk("123456", "123456")); assertFalse(talk("123456", "123457"))
    }

    @Test fun theIdentityIsAValidSelfSignedCertificateAndSurvivesSaving() {
        val i = AdbIdentity.create(); i.cert.checkValidity(); i.cert.verify(i.cert.publicKey)
        val back = AdbIdentity.load(i.save()); assertEquals(i.cert, back.cert); assertArrayEquals(i.publicKey, back.publicKey)
        val sig = Signature.getInstance("SHA256withRSA").run { initSign(back.key); update(1); sign() }; assertTrue(Signature.getInstance("SHA256withRSA").run { initVerify(back.cert.publicKey); update(1); verify(sig) })
        val raw = java.util.Base64.getDecoder().decode(String(i.publicKey).substringBefore(' ')); assertEquals(524, raw.size); assertEquals(64, raw[0].toInt()); assertEquals(listOf<Byte>(1, 0, 1, 0), raw.takeLast(4))
    }
}
