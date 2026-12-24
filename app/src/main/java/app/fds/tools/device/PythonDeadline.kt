package app.fds.tools.device

/** Host monotonic clock. A write denied at the deadline can race the poll loop. */
internal class PythonDeadline(private val budget: Long, private val now: () -> Long) {
    private val start = now()
    fun remaining() = budget - (now() - start)
    fun expired() = remaining() <= 0
    fun failure(cancelled: Boolean, timeout: Boolean, reason: String?): String {
        if (cancelled) return "已被你终止"
        val detail = reason.orEmpty().replace(Regex("[\\p{Cntrl}]"), " ").take(160)
        val message = if (timeout) "Python 运行超时（${budget} 毫秒），已中止" else "Python 运行中断，未收到结果"
        return if (detail.isBlank()) message else "$message。最近一次写入被拒：$detail"
    }
}

/** Lifecycle guard, not a role grant. Once invalidated, a callback cannot revive. */
internal class PythonCallbackGate(private val valid: () -> Boolean) {
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)

    fun live(): Boolean {
        if (closed.get()) return false
        if (!runCatching { valid() }.getOrDefault(false)) close()
        return !closed.get()
    }

    fun close() { closed.set(true) }

    /** Reject queued calls before dispatch, and discard results that finish after closure. */
    fun <T> runIfLive(action: () -> T): T? {
        if (!live()) return null
        val result = action()
        return if (live()) result else null
    }
}
