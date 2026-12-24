package app.fds.relay

import java.io.InputStream
import java.security.MessageDigest

/** One local, expiring selection and review. Never creates a grant. */
internal class LocalSnapshotImportReview(
    private val broker: LocalSnapshotBroker,
    private val elapsed: () -> Long
) : AutoCloseable {
    internal class Ticket
    data class Preview(val size: Int, val sha256: String)
    private data class Pending(val ticket: Ticket, val started: Long,
                               val bytes: ByteArray? = null, val preview: Preview? = null)
    private var pending: Pending? = null
    private var closed = false
    private var lastTime = 0L

    private fun checkedNow(): Long? {
        if (closed) return null
        val now = try { elapsed() } catch (_: Exception) { -1L }
        if (now < lastTime || now !in 0..Long.MAX_VALUE / 2) {
            closed = true
            discard()
            return null
        }
        lastTime = now
        return now
    }

    private fun current(): Pending? {
        val p = pending ?: return null
        val now = checkedNow() ?: return null
        if (now - p.started >= 120_000L) {
            discard()
            return null
        }
        return p
    }

    private fun discard() {
        pending?.bytes?.fill(0)
        pending = null
    }

    @Synchronized
    fun begin(): Ticket? {
        if (closed || current() != null) return null
        val now = checkedNow() ?: return null
        return Ticket().also { pending = Pending(it, now) }
    }

    @Synchronized
    fun active(ticket: Ticket): Boolean = current()?.ticket === ticket

    @Synchronized
    fun stage(ticket: Ticket, bytes: ByteArray): Preview? {
        val p = current() ?: return null
        if (p.ticket !== ticket || p.bytes != null) return null
        if (bytes.size !in 1..MAX_BYTES) {
            discard()
            return null
        }
        val copy = bytes.copyOf()
        val hash = MessageDigest.getInstance("SHA-256").digest(copy)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val preview = Preview(copy.size, hash)
        pending = p.copy(bytes = copy, preview = preview)
        return preview
    }

    @Synchronized
    fun preview(ticket: Ticket): Preview? =
        current()?.takeIf { it.ticket === ticket }?.preview

    @Synchronized
    fun confirm(ticket: Ticket, displayed: Preview): String? {
        val p = current() ?: return null
        if (p.ticket !== ticket) return null
        if (p.preview != displayed || p.bytes == null) {
            discard()
            return null
        }
        return try { broker.importLocally(p.bytes) } finally { discard() }
    }

    @Synchronized
    fun cancel(ticket: Ticket) {
        if (pending?.ticket === ticket) discard()
    }

    @Synchronized
    override fun close() {
        closed = true
        discard()
    }

    companion object {
        const val MAX_BYTES = 262144

        /** The stream is owned/closed by the caller. Reject oversize, not truncate. */
        fun readBounded(stream: InputStream, stillWanted: () -> Boolean = { true }): ByteArray? {
            val buffer = ByteArray(MAX_BYTES + 1)
            var used = 0
            return try {
                while (used < buffer.size) {
                    if (!stillWanted()) return null
                    val requested = minOf(8192, buffer.size - used)
                    val count = stream.read(buffer, used, requested)
                    if (count < 0) return if (used == 0 || !stillWanted()) null else buffer.copyOf(used)
                    if (count == 0 || count > requested) return null
                    used += count
                }
                null
            } finally { buffer.fill(0) }
        }
    }
}
