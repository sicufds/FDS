package app.fds.relay

import java.security.MessageDigest

/**
 * Endpoint-side sequencing for the experimental ciphertext mailbox.
 * The trusted transport owner binds one instance to exactly one TLS engine
 * and serializes all HTTP/engine access. ACK means local ciphertext accepted
 * into the TLS byte stream, NOT authenticated application delivery.
 * No HTTP client, tool dispatcher, or automatic reconnect.
 */
internal class CipherMailboxEndpoint(private val elapsedMillis: () -> Long) : AutoCloseable {
    data class Frame(val sequence: Long, val bytes: ByteArray) {
        override fun toString() = "CipherFrame(sequence=$sequence, bytes=${bytes.size})"
    }

    private val started = elapsedMillis().also { require(it in 0..Long.MAX_VALUE / 2) }
    private var last = started
    private var idle = started
    private var closed = false
    private var receiving = false
    private var nextOut = 1L
    private var nextIn = 1L
    private var pendingOut: Frame? = null
    private var lastIn: Frame? = null
    private var lastInReads = 0
    private var totalBytes = 0L
    private var totalFrames = 0

    @Synchronized
    fun live(): Boolean {
        if (closed) return false
        val now = try { elapsedMillis() } catch (_: Exception) { -1L }
        if (now < last || now > Long.MAX_VALUE / 2 ||
            now - started >= 120_000L || now - idle >= 30_000L) {
            close()
            return false
        }
        last = now
        return true
    }

    private fun reserve(size: Int): Boolean {
        if (size !in 1..65_536 || totalBytes + size > 4_194_304L || totalFrames >= 1024) {
            close()
            return false
        }
        totalBytes += size
        totalFrames++
        return true
    }

    /** At most one outbound TLS chunk may be outstanding. Busy is not an ACK. */
    @Synchronized
    fun queueOutbound(bytes: ByteArray): Boolean {
        if (!live() || receiving || pendingOut != null) return false
        if (!reserve(bytes.size)) return false
        pendingOut = Frame(nextOut, bytes.copyOf())
        idle = last
        return true
    }

    /** Retry only the exact stored ciphertext; never wrap plaintext again. */
    @Synchronized
    fun outboundFrame(): Frame? {
        if (!live() || receiving) return null
        return pendingOut?.let { Frame(it.sequence, it.bytes.copyOf()) }
    }

    /** Only after transport reports the slot was acknowledged by the receiver. */
    @Synchronized
    fun confirmOutbound(sequence: Long): Boolean {
        if (!live() || receiving) return false
        if (sequence > 0 && sequence == nextOut - 1) return true
        if (pendingOut?.sequence != sequence) {
            close()
            return false
        }
        pendingOut = null
        nextOut++
        idle = last
        return true
    }

    /**
     * The owner must atomically accept the entire ciphertext chunk into its
     * bounded TLS input buffer, not dispatch plaintext directly. False/throw
     * terminates this endpoint: partially consumed TLS bytes cannot be retried.
     * An identical duplicate returns true for ACK without calling accept again.
     */
    @Synchronized
    fun receive(sequence: Long, bytes: ByteArray, accept: (ByteArray) -> Boolean): Boolean {
        if (!live()) return false
        if (receiving || bytes.size !in 1..65_536 || sequence <= 0) {
            close()
            return false
        }
        val snapshot = bytes.copyOf()
        val previous = lastIn
        if (previous != null && sequence == previous.sequence) {
            if (lastInReads >= 3 || !MessageDigest.isEqual(previous.bytes, snapshot)) {
                close()
                return false
            }
            lastInReads++
            return true
        }
        if (sequence != nextIn || !reserve(snapshot.size)) {
            close()
            return false
        }
        receiving = true
        val accepted = try { accept(snapshot.copyOf()) } catch (_: Exception) { false }
        finally { receiving = false }
        if (!accepted || !live()) {
            close()
            return false
        }
        lastIn = Frame(sequence, snapshot)
        lastInReads = 1
        nextIn++
        idle = last
        return true
    }

    @Synchronized
    override fun close() {
        closed = true
        pendingOut = null
        lastIn = null
    }
}
