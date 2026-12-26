package app.fds

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import java.util.concurrent.atomic.AtomicInteger

/**
 * 闹钟叫醒 FDS 之后，事情做完之前请系统别睡、别回收 FDS；做完马上放手，不耗着电。
 * 事情本身立刻就做，不等系统排队；系统的后台任务只负责让进程留着。
 */
internal object AwakeHold {
    private const val JOB = 47110
    private val count = AtomicInteger()
    val busy get() = count.get() > 0

    /** 在闹钟的 onReceive 里调用：返回之前就已经把 CPU 留住了。 */
    fun go(c: Context, maxMs: Long = 15 * 60_000L, block: () -> Unit) {
        val app = c.applicationContext
        val lock = try { (app.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "fds:alarm").apply { setReferenceCounted(false); acquire(maxMs) } } catch (e: Exception) { null }
        count.incrementAndGet(); ask(app)
        Thread {
            try { block() } finally {
                if (count.decrementAndGet() == 0) HoldJob.done(app)
                try { if (lock?.isHeld == true) lock.release() } catch (e: Exception) { }
            }
        }.start()
    }

    private fun ask(c: Context) { try {
        val b = JobInfo.Builder(JOB, ComponentName(c, HoldJob::class.java))
        if (Build.VERSION.SDK_INT >= 31) b.setExpedited(true) else b.setOverrideDeadline(0)
        c.getSystemService(JobScheduler::class.java).schedule(b.build())
    } catch (e: Exception) { } }

    internal fun drop(c: Context) { try { c.getSystemService(JobScheduler::class.java).cancel(JOB) } catch (e: Exception) { } }
}

/** 只占个位，见 [AwakeHold]。 */
class HoldJob : JobService() {
    private var params: JobParameters? = null
    override fun onStartJob(p: JobParameters): Boolean { if (!AwakeHold.busy) return false; params = p; now = this; return true }
    override fun onStopJob(p: JobParameters): Boolean { if (now === this) now = null; return false }

    companion object {
        private var now: HoldJob? = null
        fun done(c: Context) { Handler(Looper.getMainLooper()).post {
            if (AwakeHold.busy) return@post
            val j = now; now = null
            if (j != null) j.jobFinished(j.params, false) else AwakeHold.drop(c)
        } }
    }
}
