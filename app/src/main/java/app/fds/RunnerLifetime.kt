package app.fds

/**
 * One initial reference belongs to the synchronous entry point. Register
 * children before starting them so there is no gap on asynchronous handoff.
 * Cancellation can close admission to descendants but cannot release a thread.
 */
internal class RunnerLifetime(private val drained: () -> Unit) {
    private var references = 1
    @Volatile private var accepting = true
    @Synchronized fun stop() { accepting = false }

    fun launch(block: () -> Unit): Thread {
        synchronized(this) {
            if (!accepting || references == 0) throw java.util.concurrent.CancellationException("任务已停止")
            references++
        }
        try {
            return Thread {
                try {
                    if (accepting) block()
                } catch (e: java.util.concurrent.CancellationException) {
                    if (accepting) throw e
                } finally { exit() }
            }.also { it.start() }
        } catch (e: Throwable) {
            exit()
            throw e
        }
    }

    fun exit() {
        val last = synchronized(this) {
            check(references > 0)
            --references == 0
        }
        if (last) drained()
    }
}
