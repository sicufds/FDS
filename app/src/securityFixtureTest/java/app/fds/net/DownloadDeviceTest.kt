package app.fds.net

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 真的从网上下一个大文件：暂停、FDS 像被关掉又重新起来，都从断的地方接着下；删除才会删。 */
class DownloadDeviceTest {
    private val c: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun wait(what: String, ms: Long = 90_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!ok()) { assertTrue("$what: ${Downloads.items}", System.currentTimeMillis() < end); Thread.sleep(50) } }

    @Test fun aDownloadSurvivesPausingAndRestarting() {
        Downloads.init(c); val id = "test-apk"; Downloads.delete(id)
        // 用模型运行模块的安装包：它长期保留。FDS 自己的旧版本只留最近几个，拿它测，过几天就 404
        val i = Downloads.Item(id, "测试", listOf("https://github.com/sicufds/fds-releases/releases/download/onnx-1.1.0/FDS-ONNX-1.1.0.apk"), Downloads.Kind.KEEP, "a.apk")
        try {
            Downloads.start(c, i); wait("starts") { Downloads.find(id)!!.done > 2_000_000 }; Downloads.pause(id); assertEquals(Downloads.Phase.PAUSED, Downloads.find(id)!!.phase)
            wait("settles") { Downloads.part(i).length().let { n -> Thread.sleep(700); n == Downloads.part(i).length() } }; val had = Downloads.part(i).length(); assertTrue("$had", had in 2_000_000..16_266_837)
            Thread.sleep(1_000); assertEquals("暂停就是停下", had, Downloads.part(i).length())
            // 像 FDS 被系统关掉：状态是「正在下」，但没有人在下。重新起来以后自己接上
            val prefs = c.getSharedPreferences("fds_downloads", Context.MODE_PRIVATE); val list = Downloads.decode(prefs.getString("downloads_v1", null)); assertEquals(Downloads.Phase.PAUSED, list.single { it.id == id }.phase); assertTrue(list.single { it.id == id }.tag.isNotEmpty())
            Downloads.hold(); Downloads.go(id); wait("goes on from there") { Downloads.find(id)!!.done > had + 500_000 || Downloads.find(id)!!.phase == Downloads.Phase.DONE }; assertTrue(Downloads.part(i).length() >= had || Downloads.find(id)!!.phase == Downloads.Phase.DONE)
            wait("finishes", 240_000) { Downloads.find(id)!!.phase != Downloads.Phase.RUN }; assertEquals("${Downloads.find(id)}", Downloads.Phase.DONE, Downloads.find(id)!!.phase); assertEquals(16_266_838L, Downloads.file(i).length())
            assertTrue("拼起来的安装包是完整的", c.packageManager.getPackageArchiveInfo(Downloads.file(i).path, 0)?.versionName == "1.1.0")
        } finally { Downloads.delete(id) }
        assertNull(Downloads.find(id)); assertFalse(Downloads.file(i).exists()); assertFalse(Downloads.part(i).exists())
    }
}
