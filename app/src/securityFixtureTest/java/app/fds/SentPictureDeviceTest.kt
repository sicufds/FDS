package app.fds

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.tools.files.Inbox
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 发出去的图片真的画在气泡里，点一下能看到整张。 */
class SentPictureDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val f = File(Inbox.dir(ctx), "0101000000_test-red.png")
    private var page: MainActivity? = null

    @After fun tearDown() { page?.let { inst.runOnMainSync { it.finish() } }; f.delete() }

    private fun picture(): Rect {
        val end = SystemClock.uptimeMillis() + 30_000
        fun visit(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? { if (n == null) return null; if (n.contentDescription?.toString() == "图片 test-red.png") return n; for (i in 0 until n.childCount) visit(n.getChild(i))?.let { return it }; return null }
        while (SystemClock.uptimeMillis() < end) {
            if (android.os.Build.VERSION.SDK_INT >= 34) inst.uiAutomation.clearCache()
            visit(inst.uiAutomation.rootInActiveWindow)?.let { n -> return Rect().also { n.getBoundsInScreen(it) } }
            Thread.sleep(200)
        }
        throw AssertionError("picture not shown")
    }

    @Test fun pictureIsDrawnAndOpens() {
        check(ctx.packageName == "app.fds.android.securitytest")
        Bitmap.createBitmap(3000, 1500, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.RED); f.outputStream().use { o -> it.compress(Bitmap.CompressFormat.PNG, 100, o) } }
        val a = inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity; page = a
        inst.runOnMainSync { a.setContent { FdsTheme { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier) { SentPictureRow(sentPictures(ChatView.PICTURES + ChatView.attachNote(listOf(f.name)))) } } } }
        val small = picture(); Thread.sleep(800)
        assertEquals(Color.RED, inst.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false).getPixel(small.centerX(), small.centerY()))
        val at = SystemClock.uptimeMillis()
        for ((k, d) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 60L)) {
            val e = MotionEvent.obtain(at, at + d, k, small.exactCenterX(), small.exactCenterY(), 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            assertTrue(inst.uiAutomation.injectInputEvent(e, true)); e.recycle(); Thread.sleep(60)
        }
        Thread.sleep(1500)
        assertTrue("large", picture().width() > small.width())
        val s = inst.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        assertEquals(Color.RED, s.getPixel(s.width / 2, s.height / 2))
    }
}
