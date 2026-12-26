package app.fds

import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.tools.device.CodeWorkspace
import java.io.File
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** 仅对话用的 Python 真的能做出动画，也真的什么都碰不到。 */
class ChatBoxDeviceTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private val mine get() = File(CodeWorkspace.root(c), "files/别人的.txt")
    @After fun clean() { ChatBox.home(c).deleteRecursively(); mine.delete() }
    private fun run(code: String) = ChatBox.run(c, code.trimIndent()) { false }.also { android.util.Log.i("FdsPython", "chat box ok=${it.ok} ${it.files} ${it.text.take(200).replace('\n', ' ')}") }

    @Test fun itDrawsAnAnimationAndTouchesNothing() {
        check(c.packageName == "app.fds.android.securitytest"); org.junit.Assume.assumeTrue(ChatBox.ready)
        mine.parentFile!!.mkdirs(); mine.writeText("不能看到")
        val r = run("""
            from PIL import Image, ImageDraw
            frames = []
            for i in range(25):
                im = Image.new('L', (320, 180), 255); d = ImageDraw.Draw(im)
                for x, s in ((60 + i * 3, 1), (260 - i * 3, -1)):
                    d.ellipse((x - 9, 60, x + 9, 78), fill=0); d.line((x, 78, x, 120), fill=0, width=4)
                    d.line((x, 90, x + s * (12 + i % 5 * 5), 88), fill=0, width=3); d.line((x, 120, x - 10, 150), fill=0, width=3); d.line((x, 120, x + 10, 150), fill=0, width=3)
                frames.append(im)
            frames[0].save('fight.gif', save_all=True, append_images=frames[1:], duration=400, loop=0)
            print('做好了', len(frames))
        """)
        assertTrue(r.text, r.ok); assertEquals(r.text, listOf("fight.gif"), r.files.map { it.substringAfter('/') }); assertTrue(r.text, "做好了 25" in r.text)
        assertTrue("真的是会动的图", ImageDecoder.decodeDrawable(ImageDecoder.createSource(File(ChatBox.home(c), r.files[0]))) is AnimatedImageDrawable)

        val look = run("""
            import os
            print('清单', sorted(os.listdir('.')))
            for p in ('/sdcard/Download', '${mine.path}', '${c.filesDir.path}'):
                try: print('看到了', p, os.listdir(p) if os.path.isdir(p) else open(p).read())
                except Exception as e: print('没有', type(e).__name__)
            try:
                import urllib.request; urllib.request.urlopen('http://example.com', timeout=5).read(); print('连上了')
            except Exception as e: print('不能联网')
        """)
        assertTrue(look.text, look.ok && "不能联网" in look.text); for (no in listOf("看到了", "连上了", "不能看到", "fight.gif")) assertFalse(look.text, no in look.text)
        assertFalse(run("import fds\nprint(fds.screen.read())").ok); val bad = run("print(没有这个)"); assertFalse(bad.ok); assertTrue(bad.text, "NameError" in bad.text)
        assertTrue("用完就删", File(c.cacheDir, "chatbox").listFiles().isNullOrEmpty())
    }
}
