package app.fds.core.cage

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.CageRuntime
import app.fds.FdsApp
import app.fds.Workspaces
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** 另一台手机来的图片：换名字、改小以后仍然认得，要送出去时一定当面问。 */
class RemotePicturesDeviceTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private val dir get() = File(Workspaces.root(c), "files/devices/link_test")
    @After fun clean() { dir.deleteRecursively() }

    private fun picture(color: Int): ByteArray = ByteArrayOutputStream().also { o -> Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, o) }.toByteArray()
    private fun args(path: String) = buildJsonObject { put("path", path) }

    @Test fun aRemotePictureKeepsItsOriginAndIsAskedAbout() {
        check(c.packageName == "app.fds.android.securitytest"); dir.mkdirs()
        val secret = picture(0xff102030.toInt()); val plain = picture(0xff908070.toInt()); val l = RemotePictures.ledger(c)
        l.add(PictureLedger.Origin(PictureLedger.digest(secret), secret.size.toLong(), "link", "备用机", 1, setOf(Holds.SCREEN, Holds.NOTIFICATION), 1))
        l.add(PictureLedger.Origin(PictureLedger.digest(plain), plain.size.toLong(), "link", "备用机", 2, setOf(Holds.SCREEN), 1))
        File(dir, "a.png").writeBytes(secret); File(dir, "b.png").writeBytes(plain); File(dir, "随便 改名.dat").writeBytes(secret)
        assertNotNull(RemotePictures.named(c, args("files/devices/link_test/a.png"))); assertNotNull(RemotePictures.named(c, args("files/devices/link_test/随便 改名.dat")))
        assertNotNull("写在清单里也要找得到", RemotePictures.named(c, buildJsonObject { put("files", buildJsonArray { add("files/devices/link_test/b.png"); add("files/devices/link_test/a.png") }) }))
        assertNull(RemotePictures.named(c, args("files/devices/link_test/b.png"))); assertNull(RemotePictures.named(c, args("不存在.png")))

        File(dir, "small.png").writeBytes(picture(0xff112233.toInt())); RemotePictures.follow(c, File(dir, "a.png"), File(dir, "small.png"))
        assertNotNull("改过的图跟着原图走", RemotePictures.named(c, args("files/devices/link_test/small.png")))

        val look = (c.applicationContext as FdsApp).core.registry.get("vision.look")!!.descriptor
        val asked = CageRuntime.decide(c, "local:main", null, look, args("files/devices/link_test/a.png"))
        assertTrue(asked.toString(), asked.verdict == CageGate.Verdict.DENY || asked.verdict == CageGate.Verdict.ASK && asked.grants.isEmpty() && "备用机" in asked.note)
        val other = CageRuntime.decide(c, "local:main", null, look, args("files/devices/link_test/b.png")); assertEquals("", other.note)

        // 交给智能体看之前也要查：没有通知授权的云端拿不到
        assertTrue(NotificationDelivery.effects("image.view", args("files/devices/link_test/a.png"), Recipient.EXTERNAL_AGENT).isNotEmpty())
        assertTrue(NotificationDelivery.effects("image.view", args("files/devices/link_test/b.png"), Recipient.EXTERNAL_AGENT).isEmpty())
    }
}
