package app.fds.update

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.BuildConfig
import app.fds.UpdateService
import app.fds.Updater
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Test

/** 真实下载服务，地址指向本机不通的端口：取消、换版本都必须生效，且不留下「下载失败」。 */
class UpdateCancelTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    private fun info(v: String) = Updater.Info(v, "", "https://127.0.0.1:1/$v.apk")
    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < end) { if (ok()) return; Thread.sleep(100) }
        fail(what + " running=" + UpdateService.running + " version=" + UpdateService.version)
    }

    @Before fun setUp() {
        assumeFalse(BuildConfig.FDS_WORKER_PRODUCTION)
        prefs.edit().putString("update_mirrors", "https://127.0.0.1:1/").commit()
    }
    @After fun tearDown() {
        Updater.discard(c)
        prefs.edit().remove("update_mirrors").commit()
        until("stopped") { !UpdateService.running }
    }

    @Test fun cancelStopsTheDownloadAndSwitchTakesTheNewerVersion() {
        Updater.startDownload(c, info("99.0.1"))
        until("first download runs") { UpdateService.running && UpdateService.version == "99.0.1" }
        assertEquals("99.0.1", Updater.progress(c)!!.version)

        Updater.startDownload(c, info("99.0.2"))
        assertEquals("99.0.2", Updater.progress(c)!!.version)
        until("switched to the newer version") { UpdateService.running && UpdateService.version == "99.0.2" }

        Updater.discard(c)
        assertNull(Updater.progress(c))
        until("cancelled") { !UpdateService.running }
        Thread.sleep(1000)
        assertFalse(UpdateService.running)
        assertFalse("cancel must not look like a failure", prefs.getBoolean("update_dl_failed", false))
        assertNull(Updater.progress(c))
    }
}
