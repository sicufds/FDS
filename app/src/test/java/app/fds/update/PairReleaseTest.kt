package app.fds.update

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import org.junit.Assert.*
import org.junit.Test

class PairReleaseTest {
    companion object {
        // Fresh disposable signer generated in the JVM test process, never
        // a real FDS signing key or a shipped test private key.
        private val keys by lazy {
            val dir = Files.createTempDirectory("fds-pair-test").toFile()
            try {
                val store = File(dir, "fixture.p12")
                val cmd = File(System.getProperty("java.home"), "bin/keytool").absolutePath
                val process = ProcessBuilder(cmd, "-genkeypair", "-alias", "fixture",
                    "-keystore", store.path, "-storetype", "PKCS12",
                    "-storepass", "fixture-only", "-keypass", "fixture-only",
                    "-keyalg", "RSA", "-keysize", "2048", "-validity", "2",
                    "-dname", "CN=FDS disposable unit test").redirectErrorStream(true).start()
                val output = process.inputStream.bufferedReader().use { it.readText() }
                check(process.waitFor() == 0) { output }
                val ks = KeyStore.getInstance("PKCS12")
                store.inputStream().use { ks.load(it, "fixture-only".toCharArray()) }
                (ks.getKey("fixture", "fixture-only".toCharArray()) as PrivateKey) to
                    ks.getCertificate("fixture").encoded
            } finally { dir.deleteRecursively() }
        }

        private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString("") { "%02x".format(it) }
        private val pin get() = hash(keys.second)
        private fun sign(bytes: ByteArray) = Signature.getInstance("SHA256withRSA").run {
            initSign(keys.first); update(bytes); sign()
        }
        private val data = "synthetic APK fixture".toByteArray()
        internal fun fixture() = requireNotNull(verified()) to data.copyOf()

        private fun body(sequence: Long = 7, host: Long = 407, worker: Long = 2,
            channel: String = "stable") = ("""
            FDS-PAIR-1
            channel=$channel
            sequence=$sequence
            protocol=2
            abi=arm64-v8a
            minSdk=29
            hostVersion=$host
            hostBytes=${data.size}
            hostSha256=${hash(data)}
            workerVersion=$worker
            workerBytes=${data.size}
            workerSha256=${hash(data)}
        """.trimIndent() + "\n").toByteArray()

        private fun verified(bytes: ByteArray = body()) =
            PairRelease.verify(bytes, sign(bytes), keys.second, pin, PairRelease.Channel.STABLE)
    }

    @Test fun genuinePinnedSignatureAndFixedLocations() {
        val m = requireNotNull(verified())
        assertEquals(7L, m.sequence)
        assertEquals(PairRelease.HOST, m.host.packageName)
        assertEquals(PairRelease.WORKER, m.worker.packageName)
        assertTrue(m.host.url.endsWith("/pair-stable-7/FDS.apk"))
        assertTrue(m.worker.url.endsWith("/pair-stable-7/FDS-PythonWorker.apk"))
    }

    @Test fun unsignedChangesWrongCertificateAndChannelFail() {
        val b = body()
        assertNull(PairRelease.verify(body(8), sign(b), keys.second, pin, PairRelease.Channel.STABLE))
        assertNull(PairRelease.verify(b, sign(b), keys.second, "0".repeat(64), PairRelease.Channel.STABLE))
        assertNull(PairRelease.verify(b, sign(b), keys.second, pin, PairRelease.Channel.PREVIEW))
        assertNull(PairRelease.verify(b, ByteArray(256), keys.second, pin, PairRelease.Channel.STABLE))
    }

    @Test fun signedMalformedPayloadStillRejected() {
        val s = body().toString(Charsets.US_ASCII)
        for (bad in listOf(s.replace("sequence=7", "sequence=07"),
            s.replace("protocol=2", "protocol=1"),
            s.replace("abi=arm64-v8a", "abi=x86_64"),
            s.replace("minSdk=29", "minSdk=28"),
            s.replace("workerBytes=${data.size}", "workerBytes=999999999"),
            s + "url=https://evil.invalid/x.apk\n", s.replace("\n", "\r\n"),
            s.replace("workerVersion=2", "workerVersion=2\nworkerVersion=3"))) {
            assertNull(verified(bad.toByteArray()))
        }
    }

    @Test fun rollbackAndSameSequenceConflictRefusedEvenWhenWorkerMissing() {
        val m = requireNotNull(verified())
        val f = PairRelease.Floor(7, m.digest, 407, 2)
        assertTrue(PairRelease.allowed(m,f,407,0,1,407,2))
        assertFalse(PairRelease.allowed(requireNotNull(verified(body(6))),f,407,0,1,407,2))
        assertFalse(PairRelease.allowed(requireNotNull(verified(body(7,408,2))),f,407,0,1,407,2))
        assertFalse(PairRelease.allowed(requireNotNull(verified(body(8,407,1))),null,407,0,1,407,2))
        assertFalse(PairRelease.allowed(m,null,408,0,1,0,0))
        assertFalse(PairRelease.allowed(m,null,407,0,8,0,0))
        assertTrue(PairRelease.allowed(requireNotNull(verified(body(8,408,3))),f,407,2,1,407,2))
    }

    @Test fun exactStreamHashAndSizeRequiredBeforeCommit() {
        val a = requireNotNull(verified()).host
        val out = ByteArrayOutputStream()
        PairRelease.copyVerified(a, ByteArrayInputStream(data),out)
        assertArrayEquals(data,out.toByteArray())
        for (bad in listOf(data.copyOf(data.size - 1), data + byteArrayOf(1),
            data.copyOf().also { it[0] = 0 })) {
            try {
                PairRelease.copyVerified(a,ByteArrayInputStream(bad),ByteArrayOutputStream())
                fail("unverified bytes were accepted")
            } catch (_: SecurityException) { }
        }
    }
}
