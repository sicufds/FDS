package app.fds

import app.fds.relay.PinnedTlsProbe
import app.fds.relay.AuthorizedTlsProbe
import app.fds.relay.CipherMailboxEndpoint
import app.fds.relay.BoundedTlsMailboxProbe
import app.fds.relay.CipherMailboxPump
import app.fds.relay.CipherMailboxTransport
import app.fds.relay.CipherMailboxWire
import app.fds.relay.LocalGrantGate
import java.security.interfaces.ECPublicKey
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.SSLException
import org.junit.Assert.*
import org.junit.Test

class PinnedTlsProbeTest {
    private data class Identity(val managers: Array<KeyManager>, val pin: String, val key: ECPublicKey)
    private fun identity(dir: File, name: String, role: String): Identity {
        // Fresh synthetic test keys; never uses device or production credentials.
        val file = File(dir, "$name.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
        val process = ProcessBuilder(keytool, "-genkeypair", "-alias", name, "-keyalg", "EC",
            "-groupname", "secp256r1", "-sigalg", "SHA256withECDSA",
            "-dname", "CN=$name", "-validity", "2", "-ext", "KU=digitalSignature",
            "-ext", "EKU=$role", "-storetype", "PKCS12", "-keystore", file.absolutePath,
            "-storepass", "test-only", "-keypass", "test-only", "-noprompt")
            .redirectErrorStream(true).start()
        if (!process.waitFor(20, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            error("test key generation timeout")
        }
        check(process.exitValue() == 0) { "test key generation failed" }
        val ks = KeyStore.getInstance("PKCS12")
        file.inputStream().use { ks.load(it, "test-only".toCharArray()) }
        val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        km.init(ks, "test-only".toCharArray())
        val cert = ks.getCertificate(name) as X509Certificate
        return Identity(km.keyManagers, PinnedTlsProbe.fingerprint(cert), cert.publicKey as ECPublicKey)
    }

    private fun withIdentities(run: (Identity, Identity) -> Unit) {
        val dir = Files.createTempDirectory("fds-tls-test-").toFile()
        try { run(identity(dir, "client", "clientAuth"), identity(dir, "server", "serverAuth")) }
        finally { dir.deleteRecursively() }
    }

    // In-memory transport: two independent TLS engines connected only by byte buffers.
    private class Pairing(val client: SSLEngine, val server: SSLEngine) {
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
                check(r.status == SSLEngineResult.Status.OK) { "unexpected wrap: ${r.status}" }
                return r.bytesProduced() > 0 || r.handshakeStatus != status
            }
            if (status == SSLEngineResult.HandshakeStatus.NEED_UNWRAP ||
                status.name == "NEED_UNWRAP_AGAIN" || (status == done && input.position() > 0)) {
                if (input.position() == 0 && status.name != "NEED_UNWRAP_AGAIN") return false
                input.flip()
                sink.clear()
                val r = try { engine.unwrap(input, sink) } finally { input.compact() }
                check(r.status == SSLEngineResult.Status.OK ||
                    r.status == SSLEngineResult.Status.BUFFER_UNDERFLOW) { "unexpected unwrap: ${r.status}" }
                check(r.bytesProduced() == 0) { "unexpected application bytes during handshake" }
                return r.bytesConsumed() > 0 || r.handshakeStatus != status
            }
            return false
        }

        fun handshake() {
            client.beginHandshake()
            server.beginHandshake()
            repeat(512) {
                val a = step(client, s2c, c2s)
                val b = step(server, c2s, s2c)
                if (client.handshakeStatus == done && server.handshakeStatus == done &&
                    c2s.position() == 0 && s2c.position() == 0) return
                check(a || b) { "TLS handshake stalled" }
            }
            error("TLS handshake exceeded test budget")
        }

        fun transferMailboxProbe() {
            val tx = CipherMailboxEndpoint { 1000L }
            val rx = CipherMailboxEndpoint { 1000L }
            repeat(2) { index ->
                val plain = "synthetic-mailbox-$index".toByteArray()
                val wire = ByteBuffer.allocate(65536)
                val w = client.wrap(ByteBuffer.wrap(plain), wire)
                assertEquals(SSLEngineResult.Status.OK, w.status)
                assertEquals(plain.size, w.bytesConsumed())
                wire.flip()
                val raw = ByteArray(wire.remaining()).also { wire.get(it) }
                assertTrue(tx.queueOutbound(raw))
                val frame = requireNotNull(tx.outboundFrame())
                var unwraps = 0
                assertTrue(rx.receive(frame.sequence, frame.bytes) { cipher ->
                    unwraps++
                    val input = ByteBuffer.wrap(cipher)
                    val output = ByteBuffer.allocate(65536)
                    val result = server.unwrap(input, output)
                    assertEquals(SSLEngineResult.Status.OK, result.status)
                    assertFalse(input.hasRemaining())
                    output.flip()
                    val decoded = ByteArray(output.remaining()).also { output.get(it) }
                    assertArrayEquals(plain, decoded)
                    true
                })
                val retry = requireNotNull(tx.outboundFrame())
                assertEquals(frame.sequence, retry.sequence)
                assertTrue(rx.receive(retry.sequence, retry.bytes) {
                    unwraps++
                    false
                })
                assertEquals(1, unwraps)
                assertTrue(tx.confirmOutbound(frame.sequence))
                assertNull(tx.outboundFrame())
            }
            tx.close()
            rx.close()
        }

        fun transferProbe(tamper: Boolean = false): ByteArray {
            val plain = "synthetic-fds-probe".toByteArray()
            val source = ByteBuffer.wrap(plain)
            val wire = ByteBuffer.allocate(65536)
            val wrapped = client.wrap(source, wire)
            assertEquals(SSLEngineResult.Status.OK, wrapped.status)
            assertEquals(plain.size, wrapped.bytesConsumed())
            wire.flip()
            val raw = ByteArray(wire.remaining())
            wire.duplicate().get(raw)
            assertFalse(String(raw, Charsets.ISO_8859_1).contains(String(plain)))
            if (tamper) {
                val last = wire.limit() - 1
                wire.put(last, (wire.get(last).toInt() xor 1).toByte())
            }
            val out = ByteBuffer.allocate(65536)
            val result = server.unwrap(wire, out)
            assertEquals(SSLEngineResult.Status.OK, result.status)
            out.flip()
            return ByteArray(out.remaining()).also { out.get(it) }
        }
    }

    @Test fun matchingMutualPinsNegotiateTls13AndProtectProbe() = withIdentities { c, s ->
        val client = PinnedTlsProbe.create(true, c.managers, s.pin)
        val server = PinnedTlsProbe.create(false, s.managers, c.pin)
        assertFalse(client.verifyEstablished())
        assertFalse(server.verifyEstablished())
        assertArrayEquals(arrayOf("TLSv1.3"), client.engine.enabledProtocols)
        assertTrue(server.engine.needClientAuth)
        val pair = Pairing(client.engine, server.engine)
        pair.handshake()
        assertTrue(client.verifyEstablished())
        assertTrue(server.verifyEstablished())
        assertArrayEquals("synthetic-fds-probe".toByteArray(), pair.transferProbe())
    }

    /** In-memory mirror of the wire contract; actual HTTP is not exercised here. */
    private class WireRelay {
        private val pending = arrayOfNulls<ByteArray>(2)
        private val acked = longArrayOf(0, 0)
        val closed = booleanArrayOf(false, false)
        fun transport(role: Int): CipherMailboxTransport = object : CipherMailboxTransport {
            override fun exchange(request: ByteArray): ByteArray? {
                if (closed[role]) return null
                val wire = CipherMailboxWire
                fun code(value: Int) = byteArrayOf(value.toByte())
                return when (request[0].toInt()) {
                    wire.OFFER -> {
                        val seq = ByteBuffer.wrap(request, 1, 4).int.toLong()
                        if (seq == acked[role]) code(wire.ACKED)
                        else if (pending[role] == null) {
                            pending[role] = request.copyOf().apply { this[0] = wire.FRAME.toByte() }
                            code(wire.ACCEPTED)
                        } else {
                            val expected = request.copyOf().apply { this[0] = wire.FRAME.toByte() }
                            check(expected.contentEquals(pending[role]!!))
                            code(wire.ACCEPTED)
                        }
                    }
                    wire.PULL -> pending[1-role]?.copyOf() ?: code(wire.EMPTY)
                    wire.ACK -> {
                        val seq = ByteBuffer.wrap(request, 1, 4).int.toLong()
                        val frame = requireNotNull(pending[1-role])
                        check(seq == ByteBuffer.wrap(frame, 1, 4).int.toLong())
                        pending[1-role] = null
                        acked[1-role] = seq
                        code(wire.OK)
                    }
                    else -> code(wire.DENIED)
                }
            }
            override fun close() { closed[role] = true }
        }
    }

    @Test fun wirePumpCompletesHandshakeAndClosesTransportOnRevocation() = withIdentities { c, s ->
        val grants = LocalGrantGate({ 1000L }, "test")
        val id = requireNotNull(grants.approveLocally(LocalGrantGate.Grant(
            c.key, setOf("fds.probe"), 1060L)))
        val relay = WireRelay()
        val client = CipherMailboxPump(BoundedTlsMailboxProbe.client(
            PinnedTlsProbe.create(true, c.managers, s.pin)) { 1000L }, relay.transport(0))
        val server = CipherMailboxPump(BoundedTlsMailboxProbe.server(requireNotNull(
            AuthorizedTlsProbe.create(grants, id, s.managers))) { 1000L }, relay.transport(1))
        try {
            var ready = false
            for (i in 0 until 512) {
                assertTrue(client.step())
                assertTrue(server.step())
                if (client.ready() && server.ready()) { ready = true; break }
            }
            assertTrue(ready)
            assertTrue(client.requestProbe())
            var complete = false
            for (i in 0 until 64) {
                assertTrue(client.step())
                assertTrue(server.step())
                if (client.takeProbeResult()) { complete = true; break }
            }
            assertTrue(complete)
            assertTrue(grants.revokeLocally(id))
            assertFalse(server.step())
            assertTrue(relay.closed[1])
            assertFalse(server.step())
        } finally { client.close(); server.close() }
        assertTrue(relay.closed[0])
    }

    @Test fun wirePumpRejectsMalformedTransportResponse() = withIdentities { c, s ->
        var closed = false
        val transport = object : CipherMailboxTransport {
            override fun exchange(request: ByteArray) = byteArrayOf(CipherMailboxWire.ACCEPTED.toByte(), 0)
            override fun close() { closed = true }
        }
        val pump = CipherMailboxPump(BoundedTlsMailboxProbe.client(
            PinnedTlsProbe.create(true, c.managers, s.pin)) { 1000L }, transport)
        try {
            assertFalse(pump.step())
            assertTrue(closed)
            assertFalse(pump.step())
        } finally { pump.close() }
    }

    @Test fun boundedMailboxCompletesTlsHandshakeProbeAndRevocation() = withIdentities { c, s ->
        var now = 1000L
        var elapsed = 1000L
        val grants = LocalGrantGate({ now }, "test")
        val id = requireNotNull(grants.approveLocally(LocalGrantGate.Grant(
            c.key, setOf("fds.probe"), now + 60)))
        val authorized = requireNotNull(AuthorizedTlsProbe.create(grants, id, s.managers))
        val client = BoundedTlsMailboxProbe.client(
            PinnedTlsProbe.create(true, c.managers, s.pin)) { elapsed }
        val server = BoundedTlsMailboxProbe.server(authorized) { elapsed }
        // In-memory relay shim deliberately splits TLS records across mailbox
        // chunks, and retries the last chunk to exercise endpoint deduplication.
        var cSeq = 0L
        var sSeq = 0L
        fun move(from: BoundedTlsMailboxProbe, to: BoundedTlsMailboxProbe,
                 fromClient: Boolean): Boolean {
            val frame = from.outgoing() ?: return false
            val split = if (frame.bytes.size > 1) 1 else frame.bytes.size
            val parts = if (split == frame.bytes.size) listOf(frame.bytes)
                else listOf(frame.bytes.copyOfRange(0, split),
                    frame.bytes.copyOfRange(split, frame.bytes.size))
            for ((i, part) in parts.withIndex()) {
                val seq = if (fromClient) ++cSeq else ++sSeq
                assertTrue(to.receive(seq, part))
                if (i == parts.lastIndex) assertTrue(to.receive(seq, part.copyOf()))
            }
            assertTrue(from.acknowledge(frame.sequence))
            return true
        }
        try {
            var ready = false
            for (i in 0 until 512) {
                assertTrue(client.tick())
                assertTrue(server.tick())
                val a = move(client, server, true)
                val b = move(server, client, false)
                if (client.ready() && server.ready() && client.outgoing() == null &&
                    server.outgoing() == null) { ready = true; break }
                assertTrue("handshake stalled", a || b)
            }
            assertTrue(ready)
            assertTrue(client.requestProbe())
            assertFalse(client.requestProbe())
            var complete = false
            for (i in 0 until 64) {
                assertTrue(client.tick())
                assertTrue(server.tick())
                val a = move(client, server, true)
                val b = move(server, client, false)
                if (client.takeProbeResult()) { complete = true; break }
                assertTrue("probe stalled", a || b)
            }
            assertTrue(complete)
            assertFalse(client.takeProbeResult())
            assertTrue(grants.revokeLocally(id))
            assertFalse(server.tick())
            assertNull(server.outgoing())
            elapsed += 120_000L
            assertFalse(client.tick())
        } finally { client.close(); server.close() }
    }

    @Test fun boundedMailboxRejectsRevocationBeforeHandshake() = withIdentities { c, s ->
        val grants = LocalGrantGate({ 1000L }, "test")
        val id = requireNotNull(grants.approveLocally(LocalGrantGate.Grant(
            c.key, setOf("fds.probe"), 1300L)))
        val server = BoundedTlsMailboxProbe.server(requireNotNull(
            AuthorizedTlsProbe.create(grants, id, s.managers))) { 1000L }
        try {
            assertTrue(grants.revokeLocally(id))
            assertFalse(server.receive(1, byteArrayOf(1)))
            assertFalse(server.ready())
            assertNull(server.outgoing())
        } finally { server.close() }
    }

    @Test fun mailboxRetryDoesNotReplayTlsRecord() = withIdentities { c, s ->
        val client = PinnedTlsProbe.create(true, c.managers, s.pin)
        val server = PinnedTlsProbe.create(false, s.managers, c.pin)
        val pair = Pairing(client.engine, server.engine)
        pair.handshake()
        assertTrue(client.verifyEstablished())
        assertTrue(server.verifyEstablished())
        pair.transferMailboxProbe()
    }

    @Test fun channelRequiresExplicitProbeGrantAndParentRevocationClosesIt() = withIdentities { c, s ->
        var now = 1000L
        val grants = LocalGrantGate({ now }, "test")
        val unrelated = requireNotNull(grants.approveLocally(
            LocalGrantGate.Grant(c.key, setOf("screen.read"), now + 300)))
        assertNull(AuthorizedTlsProbe.create(grants, unrelated, s.managers))
        val parent = requireNotNull(grants.approveLocally(
            LocalGrantGate.Grant(c.key, setOf("fds.probe"), now + 300)))
        val child = requireNotNull(grants.approveChildLocally(parent,
            LocalGrantGate.Grant(c.key, setOf("fds.probe"), now + 100)))
        val server = requireNotNull(AuthorizedTlsProbe.create(grants, child, s.managers))
        val client = PinnedTlsProbe.create(true, c.managers, s.pin)
        Pairing(client.engine, server.engine).handshake()
        assertTrue(server.permitsProbe())
        assertTrue(grants.revokeLocally(parent))
        assertFalse(server.permitsProbe())
        assertTrue(server.engine.isOutboundDone || server.engine.handshakeStatus ==
            SSLEngineResult.HandshakeStatus.NEED_WRAP)
        assertFalse(server.permitsProbe())
        assertNull(AuthorizedTlsProbe.create(grants, child, s.managers))
        assertTrue(grants.isLive(unrelated, "screen.read", now + 30))
    }

    @Test fun expiredGrantClosesPreviouslyAuthenticatedChannel() = withIdentities { c, s ->
        var now = 1000L
        val grants = LocalGrantGate({ now }, "test")
        val id = requireNotNull(grants.approveLocally(
            LocalGrantGate.Grant(c.key, setOf("fds.probe"), now + 60)))
        val server = requireNotNull(AuthorizedTlsProbe.create(grants, id, s.managers))
        val client = PinnedTlsProbe.create(true, c.managers, s.pin)
        Pairing(client.engine, server.engine).handshake()
        assertTrue(server.permitsProbe())
        now += 60
        assertFalse(server.permitsProbe())
        assertNull(AuthorizedTlsProbe.create(grants, id, s.managers))
    }

    @Test fun modifiedCiphertextIsRejected() = withIdentities { c, s ->
        val client = PinnedTlsProbe.create(true, c.managers, s.pin)
        val server = PinnedTlsProbe.create(false, s.managers, c.pin)
        val pair = Pairing(client.engine, server.engine)
        pair.handshake()
        assertTrue(client.verifyEstablished())
        assertTrue(server.verifyEstablished())
        try { pair.transferProbe(tamper = true); fail("modified ciphertext accepted") }
        catch (_: SSLException) { }
    }

    @Test fun wrongServerPinFailsHandshake() = withIdentities { c, s ->
        val client = PinnedTlsProbe.create(true, c.managers, c.pin)
        val server = PinnedTlsProbe.create(false, s.managers, c.pin)
        try { Pairing(client.engine, server.engine).handshake(); fail("wrong server accepted") }
        catch (_: SSLException) { }
        assertFalse(client.verifyEstablished())
    }

    @Test fun wrongClientPinFailsHandshake() = withIdentities { c, s ->
        val client = PinnedTlsProbe.create(true, c.managers, s.pin)
        val server = PinnedTlsProbe.create(false, s.managers, s.pin)
        try { Pairing(client.engine, server.engine).handshake(); fail("wrong client accepted") }
        catch (_: SSLException) { }
        assertFalse(server.verifyEstablished())
    }

    @Test fun missingClientCertificateFailsHandshake() = withIdentities { c, s ->
        // No X509 key manager: this endpoint cannot present a client certificate.
        val client = PinnedTlsProbe.create(true, arrayOf<KeyManager>(object : KeyManager {}), s.pin)
        val server = PinnedTlsProbe.create(false, s.managers, c.pin)
        try { Pairing(client.engine, server.engine).handshake(); fail("missing client identity accepted") }
        catch (_: SSLException) { }
        assertFalse(server.verifyEstablished())
    }

    @Test fun wrongApplicationProtocolFailsHandshakeOrPostCheck() = withIdentities { c, s ->
        val client = PinnedTlsProbe.create(true, c.managers, s.pin)
        val server = PinnedTlsProbe.create(false, s.managers, c.pin)
        val params = client.engine.sslParameters
        params.applicationProtocols = arrayOf("unrelated/1")
        client.engine.sslParameters = params
        try {
            Pairing(client.engine, server.engine).handshake()
            assertFalse(client.verifyEstablished())
            assertFalse(server.verifyEstablished())
        } catch (_: SSLException) { }
    }
}
