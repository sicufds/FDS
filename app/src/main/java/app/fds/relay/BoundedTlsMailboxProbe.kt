package app.fds.relay

import java.nio.ByteBuffer
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLEngineResult.Status

/**
 * Serialized, offline TLS/mailbox integration. Only a fixed one-byte probe
 * request and response are supported; no device data or tool dispatcher.
 * A transport must call tick regularly, stop polling on false and own its
 * socket/HTTP cancellation. No automatic reconnect or plaintext fallback.
 */
internal class BoundedTlsMailboxProbe private constructor(
    private val engine: SSLEngine,
    private val clientMode: Boolean,
    elapsed: () -> Long,
    private val authorityLive: () -> Boolean,
    private val authenticated: () -> Boolean,
    private val closeIdentity: () -> Unit
) : AutoCloseable {
    private val mailbox = CipherMailboxEndpoint(elapsed)
    private val input = ByteBuffer.allocate(131072)
    private val wire = ByteBuffer.allocate(65536)
    private val plaintext = ByteBuffer.allocate(65536)
    private val empty = ByteBuffer.allocate(0)
    private var closed = false
    private var established = false
    private var requested = false
    private var sent = false
    private var received = false
    private var resultTaken = false
    private var appPending: ByteBuffer? = null

    init {
        try {
            check(engine.useClientMode == clientMode)
            engine.beginHandshake()
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    private fun live(): Boolean {
        if (closed) return false
        val ok = try { mailbox.live() && authorityLive() } catch (_: Exception) { false }
        if (!ok) close()
        return ok
    }

    private fun authenticatedNow(): Boolean =
        try { authenticated() } catch (_: Exception) { false }

    @Synchronized
    fun ready(): Boolean = live() && established &&
        engine.handshakeStatus == HandshakeStatus.NOT_HANDSHAKING && authenticatedNow()

    @Synchronized
    fun requestProbe(): Boolean {
        if (!clientMode || requested || !ready()) return false
        requested = true
        appPending = ByteBuffer.wrap(byteArrayOf(1))
        return tick()
    }

    @Synchronized
    fun takeProbeResult(): Boolean {
        if (!clientMode || resultTaken || !received || !ready()) return false
        resultTaken = true
        return true
    }

    @Synchronized
    fun outgoing(): CipherMailboxEndpoint.Frame? =
        if (live()) mailbox.outboundFrame() else null

    @Synchronized
    fun acknowledge(sequence: Long): Boolean {
        if (!live() || !mailbox.confirmOutbound(sequence)) { close(); return false }
        return tick()
    }

    @Synchronized
    fun receive(sequence: Long, bytes: ByteArray): Boolean {
        if (!live()) return false
        val accepted = mailbox.receive(sequence, bytes) {
            if (it.size > input.remaining()) false
            else { input.put(it); true }
        }
        if (!accepted) { close(); return false }
        return tick()
    }

    private fun acceptPlaintext(): Boolean {
        if (!established || !authenticatedNow() || plaintext.position() != 1 || received)
            return false
        plaintext.flip()
        val value = plaintext.get().toInt()
        if (clientMode) {
            if (!requested || !sent || value != 2) return false
        } else {
            if (value != 1) return false
            appPending = ByteBuffer.wrap(byteArrayOf(2))
        }
        received = true
        return true
    }

    /** Drives bounded work; waits without blocking when input or ACK is needed. */
    @Synchronized
    fun tick(): Boolean {
        if (!live()) return false
        try {
            repeat(64) {
                if (!live()) return false
                val status = engine.handshakeStatus
                if (status == HandshakeStatus.NOT_HANDSHAKING) {
                    if (!authenticatedNow()) { close(); return false }
                    established = true
                }
                if (status == HandshakeStatus.NEED_TASK) {
                    val task = engine.delegatedTask ?: error("missing TLS task")
                    task.run()
                    return@repeat
                }
                val wrapping = status == HandshakeStatus.NEED_WRAP ||
                    (status == HandshakeStatus.NOT_HANDSHAKING && appPending != null)
                if (wrapping) {
                    if (mailbox.outboundFrame() != null) return true
                    val application = status == HandshakeStatus.NOT_HANDSHAKING
                    val source = if (application) requireNotNull(appPending) else empty
                    wire.clear()
                    val r = engine.wrap(source, wire)
                    if (r.status != Status.OK) error("TLS wrap refused")
                    if (application && !source.hasRemaining()) { appPending = null; sent = true }
                    if (wire.position() > 0) {
                        wire.flip()
                        val bytes = ByteArray(wire.remaining()).also { wire.get(it) }
                        if (!mailbox.queueOutbound(bytes)) error("outbound limit")
                        return true
                    }
                    if (!progress(r, status)) error("TLS wrap stalled")
                    return@repeat
                }
                val again = status.name == "NEED_UNWRAP_AGAIN"
                if (input.position() == 0 && !again) return true
                input.flip()
                plaintext.clear()
                val r = try { engine.unwrap(input, plaintext) } finally { input.compact() }
                if (r.status != Status.OK && r.status != Status.BUFFER_UNDERFLOW)
                    error("TLS unwrap refused")
                if (plaintext.position() != 0 && !acceptPlaintext())
                    error("unauthorized probe data")
                if (r.status == Status.BUFFER_UNDERFLOW) {
                    if (!input.hasRemaining()) error("TLS input limit")
                    return true
                }
                if (!progress(r, status)) return true
            }
            error("TLS work budget exceeded")
        } catch (_: Exception) {
            close()
            return false
        }
    }

    private fun progress(r: SSLEngineResult, before: HandshakeStatus) =
        r.bytesConsumed() != 0 || r.bytesProduced() != 0 || r.handshakeStatus != before

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        mailbox.close()
        input.clear()
        wire.clear()
        plaintext.clear()
        appPending = null
        try { closeIdentity() } catch (_: Exception) { }
        try { engine.session.invalidate() } catch (_: Exception) { }
        try { engine.closeOutbound() } catch (_: Exception) { }
    }

    companion object {
        fun server(channel: AuthorizedTlsProbe, elapsed: () -> Long): BoundedTlsMailboxProbe =
            BoundedTlsMailboxProbe(channel.engine, false, elapsed, channel::grantLive,
                channel::permitsProbe, channel::close)

        fun client(channel: PinnedTlsProbe.Channel, elapsed: () -> Long): BoundedTlsMailboxProbe =
            BoundedTlsMailboxProbe(channel.engine, true, elapsed, { true },
                channel::verifyEstablished, {})
    }
}
