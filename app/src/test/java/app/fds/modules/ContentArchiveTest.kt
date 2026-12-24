package app.fds.modules

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class ContentArchiveTest {
    private val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val key = ModuleKeyPolicy.Key.parse(Base64.getEncoder().encodeToString(kp.public.encoded))
    private val body = "sample".toByteArray()
    private val json = """{"schemaVersion":2,"hostApi":2,"id":"fds.demo.book","versionCode":1,"kind":"content","runtime":"none","keyId":"${key.keyId}","display":{"title":"demo","summary":"sample"},"files":[{"role":"reference","path":"reference/a.txt","bytes":6,"sha256":"${ContentArchive.digest(body)}"}],"capabilities":[],"toolRequests":[]}"""
    private fun data(manifest:String=json):Map<String,ByteArray> {
        val raw=manifest.toByteArray()
        val sig=Signature.getInstance("SHA256withECDSA").run {
            initSign(kp.private)
            update("FDS-MODULE-V2\u0000".toByteArray())
            update(raw)
            sign()
        }
        return mapOf("module.json" to raw,"module.sig" to sig,"reference/a.txt" to body)
    }
    private fun read(files:Map<String,ByteArray>) = ContentArchive.read(ContentArchive.pack(files)) { key to "test" }
    @Test fun completeZipAndMatchingDirectoryRequired() {
        val valid = ContentArchive.pack(data())
        fun verify(b: ByteArray) = ContentArchive.read(b) { key to "test" }
        assertEquals("sample", verify(valid).materials.single())
        val changed = valid.copyOf()
        val central = java.nio.ByteBuffer.wrap(valid).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(valid.size - 6)
        changed[central + 46] = 'x'.code.toByte()
        for (bad in listOf(valid.copyOf(valid.size - 1),valid + byteArrayOf(1),changed))
            assertTrue(runCatching { verify(bad) }.isFailure)
    }

    @Test fun signedContentOnly() {
        assertEquals(listOf("sample"),read(data()).materials)
        for (invalid in listOf(data()+("reference/a.txt" to "change".toByteArray()),
            data()+("../a.txt" to body),data()+("src/main.py" to body),
            data()+("module.json" to (json+" ").toByteArray()),
            data(json.replace("content","script")),data(json.replace("[]","[1]")),
            data(json.replaceFirst("{","{\"kind\":\"content\",")))) {
            assertTrue(runCatching { read(invalid) }.isFailure)
        }
    }
}
