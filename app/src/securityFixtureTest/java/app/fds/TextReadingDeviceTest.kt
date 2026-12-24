package app.fds

import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 文字识别照常工作，而它自带的使用统计没有发送的出口。 */
class TextReadingDeviceTest {
    @Test fun readsTextWithoutAnywhereToReportUsage() {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        val s = c.packageManager.getServiceInfo(ComponentName(c, "com.google.android.datatransport.runtime.backends.TransportBackendDiscovery"), PackageManager.GET_META_DATA)
        assertFalse("a way to report is still there", s.metaData?.keySet().orEmpty().any { it.startsWith("backend:") })
        val b = Bitmap.createBitmap(900, 300, Bitmap.Config.ARGB_8888)
        Canvas(b).apply { drawColor(Color.WHITE); val p = Paint().apply { color = Color.BLACK; textSize = 90f; isAntiAlias = true }; drawText("手机 FDS 2718", 60f, 180f, p) }
        val r = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        // 连着认几次，统计事件会攒起来；没有出口也不能影响识别
        repeat(5) { val t = Tasks.await(r.process(InputImage.fromBitmap(b, 0)), 60, TimeUnit.SECONDS).text; assertTrue(t, "手机" in t && "2718" in t) }
        r.close()
    }
}
