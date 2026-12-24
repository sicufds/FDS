package app.fds.core.isolation

/**
 * In-memory gate for one explicitly provisioned isolated worker.
 * UID must come from Binder.getCallingUid(), not IPC data. The owner must bind
 * a dedicated Binder capability to a verified worker instance and close the
 * gate on death/disconnect; UID alone is not a permanent identity.
 * No device operations or authority issuance are exposed here.
 */
internal class BrokerSessionGate(
    private val workerUid: Int,
    private val hostUid: Int,
    private val elapsedMillis: () -> Long,
    lifetimeMillis: Long,
    private val maxCalls: Int
) {
    private val started = elapsedMillis()
    private val lifetime = lifetimeMillis
    private var lastTime = started
    private var lastSequence = 0L
    private var used = 0
    private var closed = false

    init {
        require(workerUid > 0 && hostUid > 0 && workerUid != hostUid)
        require(started >= 0 && lifetimeMillis in 1..120_000L && maxCalls in 1..256)
    }

    /** All methods are synchronized; one accepted sequence may be consumed only once. */
    @Synchronized
    fun consume(callerUid: Int, sequence: Long): Boolean {
        if (!live(callerUid) || sequence <= lastSequence || used >= maxCalls) return false
        lastSequence = sequence
        used++
        return true
    }

    /** Recheck immediately before a privileged boundary. Does not grant resource access. */
    @Synchronized
    fun live(callerUid: Int): Boolean {
        if (closed || callerUid != workerUid) return false
        val now = try { elapsedMillis() } catch (_: Exception) {
            closed = true
            return false
        }
        // Clock failure or rollback permanently closes this ephemeral session.
        if (now < lastTime || now < started || now - started >= lifetime) {
            closed = true
            return false
        }
        lastTime = now
        return true
    }

    @Synchronized
    fun close() { closed = true }
}
