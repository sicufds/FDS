package app.fds

import android.content.Context
import app.fds.core.ai.ChatBackend
import app.fds.workerprotocol.WorkerIdentity

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal object TaskFixture {
    class ReadBarrier {
        val ready = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val finished = CountDownLatch(1)
        @Volatile var copied: Boolean? = null
    }
    @Volatile var barrier: ReadBarrier? = null
    private val pending = ThreadLocal<ReadBarrier>()
    val observeReads get() = barrier != null
    fun pauseRead() {
        val b = barrier ?: return
        b.ready.countDown()
        check(b.resume.await(12, TimeUnit.SECONDS))
        pending.set(b)
    }
    fun readOutcome(copied: Boolean) {
        val b = pending.get() ?: return
        pending.remove()
        b.copied = copied
        b.finished.countDown()
    }

    @Volatile var backend: (() -> ChatBackend)? = null
    @Volatile var rejectPin = false

    fun workerReady(context: Context): Boolean =
        context.packageName == WorkerIdentity.HOST_TEST &&
            WorkerIdentity.workerUid(context, false, if (rejectPin) "a".repeat(64) else "") != null

    fun modelFor(packageName: String): (() -> ChatBackend)? =
        if (packageName == WorkerIdentity.HOST_TEST) backend else null
}
