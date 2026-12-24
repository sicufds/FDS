package app.fds.core.isolation

import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Bound the caller's wait, not the underlying IPC execution.
 * A stuck operation retains the sole slot until it really exits: no growing
 * queue or replacement threads after a timeout. No automatic retry.
 */
internal class SingleFlightDeadline(private val timeoutMillis: Long) {
    class Unavailable : IllegalStateException()
    private val slot = Semaphore(1)

    init { require(timeoutMillis in 1..30_000) }

    fun <T> run(operation: () -> T): T {
        if (Thread.currentThread().isInterrupted || !slot.tryAcquire()) throw Unavailable()
        val task = FutureTask<T> {
            // Release after operation cleanup, before publishing its result.
            try { operation() } finally { slot.release() }
        }
        try {
            Thread(task, "fds-isolated-call").apply { isDaemon = true }.start()
        } catch (_: Exception) {
            slot.release()
            throw Unavailable()
        }
        try {
            return task.get(timeoutMillis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            // Do not cancel or release the slot while native Binder may still run.
            throw Unavailable()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw Unavailable()
        } catch (e: ExecutionException) {
            throw (e.cause as? Exception ?: Unavailable())
        }
    }
}
