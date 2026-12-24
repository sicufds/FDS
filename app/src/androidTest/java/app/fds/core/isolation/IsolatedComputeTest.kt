package app.fds.core.isolation

import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** No device actions or actual personal data. CI runs this class before installing the companion. */
@RunWith(AndroidJUnit4::class)
class IsolatedComputeTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun singleApkLuaUsesDistinctUidAndCannotAccessHostCanary() {
        assertEquals("app.fds.android.securitytest", context.packageName)
        val marker = File(context.filesDir, "fds-single-compute-canary")
        marker.writeText("synthetic canary")
        try {
            val result = requireNotNull(IsolatedComputeClient.run(context, """
                assert(io == nil and os == nil and require == nil and package == nil)
                assert(load == nil and loadfile == nil and luajava == nil and debug == nil)
                local total = 0
                for i = 1, 100 do total = total + i end
                print(total)
            """.trimIndent()))
            assertTrue(result.ok)
            assertNotEquals(Process.myUid(), result.uid)
            assertEquals("5050", result.output.trim())
            assertFalse(result.truncated)
            assertEquals("synthetic canary", marker.readText())
        } finally { marker.delete() }
    }

    @Test fun outputBoundAndInterpreterStateIsNotReused() {
        val result = requireNotNull(IsolatedComputeClient.run(context,
            "marker = 123; print(string.rep('X', 6000))"))
        assertTrue(result.ok)
        assertEquals("X".repeat(4000), result.output)
        assertTrue(result.truncated)
        val fresh = requireNotNull(IsolatedComputeClient.run(context, "assert(marker == nil); print(42)"))
        assertTrue(fresh.ok)
        assertEquals("42", fresh.output.trim())
    }

    @Test fun singleApkLoopIsTerminatedByWatchdogAndNextJobWorks() {
        val alive = AtomicReference<() -> Boolean>()
        val start = SystemClock.elapsedRealtime()
        val result = IsolatedComputeClient.run(context, "while true do end", observe = { alive.set(it) })
        assertNull(result)
        val elapsed = SystemClock.elapsedRealtime() - start
        assertTrue("early failure, not watchdog: $elapsed", elapsed >= 4500)
        assertTrue("host timeout, not watchdog: $elapsed", elapsed < 14000)
        assertFalse("old Binder still alive", requireNotNull(alive.get())())
        val fresh = requireNotNull(IsolatedComputeClient.run(context, "print('fresh')"))
        assertTrue(fresh.ok)
        assertEquals("fresh", fresh.output.trim())
    }

    @Test fun singleApkRevocationKillsBoundWorker() {
        val revoked = AtomicBoolean(false)
        val entered = CountDownLatch(1)
        val alive = AtomicReference<() -> Boolean>()
        val task = FutureTask {
            IsolatedComputeClient.run(context, "while true do end", { revoked.get() }) {
                alive.set(it)
                entered.countDown()
            }
        }
        Thread(task).apply { isDaemon = true }.start()
        try {
            assertTrue("no compute transaction", entered.await(5, TimeUnit.SECONDS))
            SystemClock.sleep(300)
            assertFalse(task.isDone)
            val stop = SystemClock.elapsedRealtime()
            revoked.set(true)
            assertNull(task.get(4, TimeUnit.SECONDS))
            assertTrue(SystemClock.elapsedRealtime() - stop < 4000)
            assertFalse("old Binder still alive", requireNotNull(alive.get())())
            val fresh = requireNotNull(IsolatedComputeClient.run(context, "print(2+3)"))
            assertTrue(fresh.ok)
            assertEquals("5", fresh.output.trim())
        } finally { revoked.set(true) }
    }
}
