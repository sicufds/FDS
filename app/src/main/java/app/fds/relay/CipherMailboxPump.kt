package app.fds.relay

import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/** Binary polling protocol. No identity, authorization or plaintext in the envelope. */
internal object CipherMailboxWire {
    const val OFFER = 1
    const val PULL = 2
    const val ACK = 3
    const val ACCEPTED = 1
    const val ACKED = 2
    const val EMPTY = 3
    const val FRAME = 4
    const val OK = 5
    const val DENIED = 6
    const val MAX_FRAME = 65536
    const val MAX_ENVELOPE = MAX_FRAME + 5

    fun sequence(op: Int, sequence: Long, bytes: ByteArray = byteArrayOf()): ByteArray {
        require(sequence in 1L..1024L && bytes.size <= MAX_FRAME)
        return ByteBuffer.allocate(5 + bytes.size).put(op.toByte())
            .putInt(sequence.toInt()).put(bytes).array()
    }

    fun frame(response: ByteArray): CipherMailboxEndpoint.Frame? {
        if (response.size !in 6..MAX_ENVELOPE || response[0].toInt() != FRAME) return null
        val seq = ByteBuffer.wrap(response, 1, 4).int.toLong()
        if (seq !in 1L..1024L) return null
        return CipherMailboxEndpoint.Frame(seq, response.copyOfRange(5, response.size))
    }
}

/** Transport owns one pre-admitted role; bounded response and concurrent cancellation required. */
internal interface CipherMailboxTransport : AutoCloseable {
    fun exchange(request: ByteArray): ByteArray?
}

/**
 * Drives one already-authorized inner TLS channel. One step at a time,
 * no queued requests. The caller schedules steps off the UI thread.
 * Transport errors close the session; no automatic reconnect or resend
 * of plaintext. Relay ACK is flow control, never authorization.
 */
internal class CipherMailboxPump(
    private val channel: BoundedTlsMailboxProbe,
    private val transport: CipherMailboxTransport
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val stepping = AtomicBoolean(false)

    private fun live(): Boolean = !closed.get() && channel.tick()

    private fun exchange(request: ByteArray): ByteArray {
        check(live())
        val response = requireNotNull(transport.exchange(request))
        check(response.size in 1..CipherMailboxWire.MAX_ENVELOPE && live())
        return response
    }

    fun step(): Boolean {
        if (closed.get() || !stepping.compareAndSet(false, true)) return false
        try {
            check(live())
            val wire = CipherMailboxWire
            channel.outgoing()?.let { frame ->
                val response = exchange(wire.sequence(wire.OFFER, frame.sequence, frame.bytes))
                check(response.size == 1)
                when (response[0].toInt()) {
                    wire.ACCEPTED -> Unit // Not yet ACKed by receiver.
                    wire.ACKED -> check(channel.acknowledge(frame.sequence))
                    else -> error("offer refused")
                }
            }
            val incoming = exchange(byteArrayOf(wire.PULL.toByte()))
            if (!incoming.contentEquals(byteArrayOf(wire.EMPTY.toByte()))) {
                val frame = requireNotNull(wire.frame(incoming))
                check(live() && channel.receive(frame.sequence, frame.bytes))
                val ack = exchange(wire.sequence(wire.ACK, frame.sequence))
                check(ack.contentEquals(byteArrayOf(wire.OK.toByte())))
            }
            check(live())
            return true
        } catch (_: Exception) {
            close()
            return false
        } finally { stepping.set(false) }
    }

    fun ready(): Boolean = !closed.get() && channel.ready()
    fun requestProbe(): Boolean = !closed.get() && channel.requestProbe()
    fun takeProbeResult(): Boolean = !closed.get() && channel.takeProbeResult()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try { transport.close() } catch (_: Exception) { }
        channel.close()
    }
}
