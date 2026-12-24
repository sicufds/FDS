package app.fds.relay

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.X509ExtendedKeyManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real Android TLS provider + AndroidKeyStore, two endpoints joined in memory.
 * Runs only under the disposable, separate-package security emulator profile.
 */
@RunWith(AndroidJUnit4::class)
class DeviceTlsHandshakeTest {
    private val clientAlias = "fds_ci_synthetic_tls_client"
    private val serverAlias = "fds_probe_tls_server_v1"
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private class ClientIdentity(private val alias: String,
                                 private val entry: KeyStore.PrivateKeyEntry) : X509ExtendedKeyManager() {
        private fun supports(types: Array<out String>?) = types?.contains("EC") == true
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? =
            if (keyType == "EC") arrayOf(alias) else null
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?,
                                       socket: Socket?): String? = if (supports(keyType)) alias else null
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?,
                                             engine: SSLEngine?): String? = if (supports(keyType)) alias else null
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?,
                                       socket: Socket?): String? = null
        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?,
                                             engine: SSLEngine?): String? = null
        override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
            if (alias == this.alias) arrayOf(entry.certificate as X509Certificate) else null
        override fun getPrivateKey(alias: String?): PrivateKey? =
            if (alias == this.alias) entry.privateKey else null
    }

    private class InMemoryHandshake(private val client: SSLEngine, private val server: SSLEngine) {
        private val c2s = ByteBuffer.allocate(262144)
        private val s2c = ByteBuffer.allocate(262144)
        private val sink = ByteBuffer.allocate(65536)
        private val empty = ByteBuffer.allocate(0)
        private val done = SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING

        private fun step(engine: SSLEngine, input: ByteBuffer, output: ByteBuffer): Boolean {
            val status = engine.handshakeStatus
            if (status == SSLEngineResult.HandshakeStatus.NEED_TASK) {
                while (true) { val task = engine.delegatedTask ?: break; task.run() }
                return true
            }
            if (status == SSLEngineResult.HandshakeStatus.NEED_WRAP) {
                val r = engine.wrap(empty, output)
                check(r.status == SSLEngineResult.Status.OK) { "wrap: ${r.status}" }
                return r.bytesProduced() > 0 || r.handshakeStatus != status
            }
            if (status == SSLEngineResult.HandshakeStatus.NEED_UNWRAP ||
                status.name == "NEED_UNWRAP_AGAIN" || (status == done && input.position() > 0)) {
                if (input.position() == 0 && status.name != "NEED_UNWRAP_AGAIN") return false
                input.flip()
                sink.clear()
                val r = try { engine.unwrap(input, sink) } finally { input.compact() }
                check(r.status == SSLEngineResult.Status.OK ||
                    r.status == SSLEngineResult.Status.BUFFER_UNDERFLOW) { "unwrap: ${r.status}" }
                check(r.bytesProduced() == 0)
                return r.bytesConsumed() > 0 || r.handshakeStatus != status
            }
            return false
        }

        fun run() {
            client.beginHandshake()
            server.beginHandshake()
            repeat(512) {
                val a = step(client, s2c, c2s)
                val b = step(server, c2s, s2c)
                if (client.handshakeStatus == done && server.handshakeStatus == done &&
                    c2s.position() == 0 && s2c.position() == 0) return
                check(a || b) { "Android TLS handshake stalled" }
            }
            error("Android TLS handshake budget exhausted")
        }

        fun probe(): ByteArray {
            val plain = "synthetic-security-ci".toByteArray()
            val wire = ByteBuffer.allocate(65536)
            val wrapped = client.wrap(ByteBuffer.wrap(plain), wire)
            assertEquals(SSLEngineResult.Status.OK, wrapped.status)
            assertEquals(plain.size, wrapped.bytesConsumed())
            wire.flip()
            val ciphertext = ByteArray(wire.remaining())
            wire.duplicate().get(ciphertext)
            assertFalse(String(ciphertext, Charsets.ISO_8859_1).contains(String(plain)))
            val out = ByteBuffer.allocate(65536)
            val read = server.unwrap(wire, out)
            assertEquals(SSLEngineResult.Status.OK, read.status)
            out.flip()
            return ByteArray(out.remaining()).also { out.get(it) }
        }
    }

    @Test fun androidKeystoreMutualTlsHandshakeAndLocalRevocation() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        // Never create/delete the probe keys in the installed production app.
        assertEquals("app.fds.android.securitytest", ctx.packageName)
        assertFalse(store().containsAlias(clientAlias))
        assertFalse(store().containsAlias(serverAlias))
        try {
            val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            generator.initialize(KeyGenParameterSpec.Builder(clientAlias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE).build())
            generator.generateKeyPair()
            val entry = store().getEntry(clientAlias, null) as KeyStore.PrivateKeyEntry
            assertNull(entry.privateKey.encoded)
            val cert = entry.certificate as X509Certificate
            val grants = LocalGrantGate({ 1000L }, "security-ci")
            val id = requireNotNull(grants.approveLocally(LocalGrantGate.Grant(
                cert.publicKey as ECPublicKey, setOf("fds.probe"), 1300L)))
            val serverPin = DeviceTlsIdentity.provisionLocally()
            val server = requireNotNull(DeviceTlsIdentity.openServerLocally(grants, id, serverPin))
            server.use {
                val client = PinnedTlsProbe.create(true,
                    arrayOf<KeyManager>(ClientIdentity(clientAlias, entry)), serverPin)
                try {
                    val handshake = InMemoryHandshake(client.engine, server.engine)
                    handshake.run()
                    assertTrue(client.verifyEstablished())
                    assertTrue(server.permitsProbe())
                    assertArrayEquals("synthetic-security-ci".toByteArray(), handshake.probe())
                    assertTrue(grants.revokeLocally(id))
                    assertFalse(server.permitsProbe())
                } finally {
                    client.engine.closeOutbound()
                }
            }
        } finally {
            store().deleteEntry(clientAlias)
            store().deleteEntry(serverAlias)
        }
    }

    @Test fun androidKeystoreBoundedMailboxProbeAndRevocation() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        // Never create/delete the probe keys in the installed production app.
        assertEquals("app.fds.android.securitytest", ctx.packageName)
        assertFalse(store().containsAlias(clientAlias))
        assertFalse(store().containsAlias(serverAlias))
        try {
            val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            generator.initialize(KeyGenParameterSpec.Builder(clientAlias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE).build())
            generator.generateKeyPair()
            val entry = store().getEntry(clientAlias, null) as KeyStore.PrivateKeyEntry
            assertNull(entry.privateKey.encoded)
            val cert = entry.certificate as X509Certificate
            val grants = LocalGrantGate({ 1000L }, "security-ci")
            val id = requireNotNull(grants.approveLocally(LocalGrantGate.Grant(
                cert.publicKey as ECPublicKey, setOf("fds.probe"), 1300L)))
            val serverPin = DeviceTlsIdentity.provisionLocally()
            val server = requireNotNull(DeviceTlsIdentity.openServerLocally(grants, id, serverPin))
            val tx = BoundedTlsMailboxProbe.client(PinnedTlsProbe.create(true,
                arrayOf<KeyManager>(ClientIdentity(clientAlias, entry)), serverPin)) { 1000L }
            val rx = BoundedTlsMailboxProbe.server(server) { 1000L }
            fun move(from: BoundedTlsMailboxProbe, to: BoundedTlsMailboxProbe): Boolean {
                val frame = from.outgoing() ?: return false
                assertTrue(to.receive(frame.sequence, frame.bytes))
                assertTrue(to.receive(frame.sequence, frame.bytes.copyOf()))
                assertTrue(from.acknowledge(frame.sequence))
                return true
            }
            try {
                var ready = false
                for (i in 0 until 512) {
                    assertTrue(tx.tick())
                    assertTrue(rx.tick())
                    val a = move(tx, rx)
                    val b = move(rx, tx)
                    if (tx.ready() && rx.ready() && tx.outgoing() == null && rx.outgoing() == null) {
                        ready = true
                        break
                    }
                    assertTrue(a || b)
                }
                assertTrue(ready)
                assertTrue(tx.requestProbe())
                var complete = false
                for (i in 0 until 64) {
                    assertTrue(tx.tick())
                    assertTrue(rx.tick())
                    val a = move(tx, rx)
                    val b = move(rx, tx)
                    if (tx.takeProbeResult()) { complete = true; break }
                    assertTrue(a || b)
                }
                assertTrue(complete)
                assertFalse(tx.takeProbeResult())
                assertTrue(grants.revokeLocally(id))
                assertFalse(rx.tick())
                assertNull(rx.outgoing())
            } finally { tx.close(); rx.close() }
        } finally {
            store().deleteEntry(clientAlias)
            store().deleteEntry(serverAlias)
        }
    }
}
