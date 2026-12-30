package app.fds.relay

import android.app.job.JobScheduler
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** FDS 被系统关掉以后靠什么起来：准点的闹钟和定期后台任务，系统都要真的收下。 */
class LinkKeeperDeviceTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val c = ins.targetContext
    private fun sh(s: String) = ParcelFileDescriptor.AutoCloseInputStream(ins.uiAutomation.executeShellCommand(s)).use { String(it.readBytes()) }
    @After fun clean() { LinkKeeper.disarm(c); sh("dumpsys deviceidle whitelist -" + c.packageName) }

    @Test fun theJobIsAcceptedOnceAndCancelled() {
        val s = c.getSystemService(JobScheduler::class.java)
        LinkKeeper.disarm(c); LinkKeeper.guard(c); LinkKeeper.guard(c)
        val jobs = s.allPendingJobs.filter { it.service.className == LinkJob::class.java.name }
        assertEquals(1, jobs.size); assertTrue(jobs[0].isPersisted); assertTrue(jobs[0].isPeriodic)
        LinkKeeper.disarm(c)
        assertTrue(s.allPendingJobs.none { it.service.className == LinkJob::class.java.name })
    }

    @Test fun theAlarmIsExactWhenBackgroundRunIsAllowed() {
        sh("dumpsys deviceidle whitelist +" + c.packageName); Thread.sleep(1500)
        LinkKeeper.arm(c, false)
        val mine = sh("dumpsys alarm").split(Regex("(?m)^\\s*(?=(?:RTC|ELAPSED)[A-Z_]* #\\d+: Alarm\\{)")).filter { "LinkReceiver" in it.take(900) && c.packageName in it.take(200) }
        assertTrue("没有定上闹钟", mine.isNotEmpty())
        assertTrue(mine[0].take(600), mine.any { Regex("window=0\\b").containsMatchIn(it.take(900)) })
    }
}
