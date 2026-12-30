package app.fds.audit

import app.fds.plugin.outside
import app.fds.tools.screen.ScreenChange
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.9.347：没成功不报成功，停止只停该停的（体验清单 S04、P01、P05、P06、Y01）。 */
class HonestResultTest {
    private fun src(p: String) = File("src/main/java/app/fds/$p").readText()

    @Test fun aFlippedSwitchCountsAsAChange() {
        val off = ScreenChange.Snap("p", listOf("蓝牙"), states = "--"); val on = ScreenChange.Snap("p", listOf("蓝牙"), states = "c-")
        assertNotEquals(off.sig, on.sig); assertEquals(off.sig, ScreenChange.Snap("p", listOf("蓝牙"), states = "--").sig)
    }

    @Test fun aFingerThatLeavesTheButtonLetsGo() {
        assertFalse(outside(50f, 20f, 100, 40, 8)); assertFalse(outside(-7f, 20f, 100, 40, 8)); assertFalse(outside(107f, 47f, 100, 40, 8))
        for ((x, y) in listOf(-9f to 20f, 109f to 20f, 50f to -9f, 50f to 49f)) assertTrue(outside(x, y, 100, 40, 8))
    }

    @Test fun theBallStopsTheTaskNotEveryPlugin() {
        val s = src("FloatingBallService.kt"); val stop = s.substring(s.indexOf("stop.text = \"停止\""), s.indexOf("val others ="))
        assertTrue("runner.cancel()" in stop); assertFalse("stopAll" in stop)
    }

    @Test fun aSharedModelModuleIsNotStoppedForEveryone() {
        val s = src("plugin/ModelRunner.kt"); val stop = s.substring(s.indexOf("fun stop()"), s.indexOf("fun close()"))
        assertTrue(Regex("if \\(!using\\) null else if \\(!shared\\) ModelWire.STOP").containsMatchIn(stop))
    }
}
