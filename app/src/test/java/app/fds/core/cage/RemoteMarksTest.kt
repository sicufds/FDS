package app.fds.core.cage

import app.fds.core.cage.CageGate.Decision
import app.fds.core.cage.CageGate.Verdict
import app.fds.core.cage.CageNetworkPolicy.Effect
import app.fds.tools.device.RemoteRunTool
import java.io.File
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** 另一台手机交来的结果和图片，标记一路跟着走（docs/DEVICE-LINK.md 第 8 节）。 */
class RemoteMarksTest {
    private fun result(vararg holds: String) = buildJsonObject { put("text", "x"); put("device", "备用机"); put("state", "SUCCEEDED"); put("holds", buildJsonArray { holds.forEach { add(it) } }) }
    private fun args() = buildJsonObject { put("device", "备用机"); put("command", "fds screen read") }

    @Test fun missingOrStrangeMarksMeanEverything() {
        assertEquals(RemoteMarks.ALL, RemoteMarks.read(null as List<String>?)); assertEquals(RemoteMarks.ALL, RemoteMarks.read(listOf("SCREEN", "以后才有的")))
        assertEquals(emptySet<Holds>(), RemoteMarks.read(emptyList<String>())); assertEquals(setOf(Holds.SCREEN), RemoteMarks.read(listOf("SCREEN")))
        assertEquals(RemoteMarks.ALL, RemoteMarks.read(JsonObject(emptyMap()))); assertEquals(RemoteMarks.ALL, RemoteMarks.read(buildJsonObject { put("holds", buildJsonArray { add(1) }) }))
    }

    @Test fun theExecutingPhoneMarksWhatIsReallyThere() {
        fun of(id: String, visible: Boolean = true, ok: Boolean = true) = RemoteMarks.of(id, ToolEffects.of(id) { "" }, visible, ok)
        assertTrue(Holds.NOTIFICATION in of("screen.read")); assertEquals(setOf(Holds.SCREEN), of("screen.read", visible = false))
        assertEquals(setOf(Holds.NOTIFICATION), of("notifications.read", visible = false)); assertEquals(setOf(Holds.PERSONAL), of("contacts.find"))
        assertTrue(of("fds.task_result").containsAll(RemoteMarks.PRIVATE)); assertTrue(of("fds.task_result", visible = false).none { it in RemoteMarks.PRIVATE })
        assertTrue("没做成只带回原因", of("notifications.read", ok = false).isEmpty()); assertEquals(RemoteMarks.ALL, of("没有的工具"))
    }

    @Test fun theAskingPhoneChecksAgainByMarks() {
        val cloud = Recipient.OWN_CLOUD_MODEL
        assertEquals(setOf(Effect.FORWARD_TO_PROVIDER), NotificationDelivery.effects("remote.run", args(), cloud, result("NOTIFICATION")))
        assertEquals(emptySet<Effect>(), NotificationDelivery.effects("remote.run", args(), cloud, result("SCREEN", "WEB")))
        assertEquals("旧版本没有标记", setOf(Effect.FORWARD_TO_PROVIDER), NotificationDelivery.effects("remote.run", args(), cloud, buildJsonObject { put("text", "x") }))
        assertEquals("执行前就要先记下当时的权限", setOf(Effect.FORWARD_TO_PROVIDER), NotificationDelivery.effects("remote.run", args(), cloud))
    }

    @Test fun withoutPermissionTheTextStaysOnThePhone() {
        // 这台没有给过交付通知的授权：带通知的、只带个人信息的都扣下，干净的原样交付
        val guard = NotificationDelivery.Guard(null, "local:main", Recipient.OWN_CLOUD_MODEL, "https://api.example.com/v1") { true }
        val before = guard.before("remote.run", args()); assertNotNull(before)
        for (r in listOf(result("NOTIFICATION"), result("PERSONAL"), buildJsonObject { put("text", "秘密"); put("state", "SUCCEEDED") })) {
            val out = guard.filter("remote.run", args(), r, before); assertNull(out.toString(), out["text"]); assertEquals("已经做完要说清楚，免得重做", r["state"], out["state"]) }
        val clean = result("SCREEN"); assertSame(clean, guard.filter("remote.run", args(), clean, before))
    }

    private fun temp() = File.createTempFile("pictures", ".json").also { it.delete() }
    private fun origin(b: ByteArray, holds: Set<Holds>, seq: Long = 1) = PictureLedger.Origin(PictureLedger.digest(b), b.size.toLong(), "link", "备用机", seq, holds, 5)

    @Test fun picturesAreKnownByContentNotByName() {
        val store = temp(); val b = ByteArray(5_000) { (it * 7).toByte() }; val dir = File(store.path + ".d").apply { mkdirs() }
        try {
            PictureLedger(store).add(origin(b, setOf(Holds.SCREEN, Holds.NOTIFICATION)))
            val l = PictureLedger(store); assertFalse(l.lost)
            val moved = File(dir, "换了名字.dat").apply { writeBytes(b) }; assertEquals("备用机", l.find(moved)!!.name); assertTrue(l.find(moved)!!.private)
            b[9] = 1; assertNull(l.find(File(dir, "同样大小").apply { writeBytes(b) })); assertNull(l.find(File(dir, "小").apply { writeBytes(ByteArray(3)) }))
            // 同一张图再收到一次、这次标记少：仍按严的算
            b[9] = 63; l.add(origin(b, setOf(Holds.SCREEN), 2)); assertTrue(PictureLedger(store).find(moved)!!.private)
            store.writeText("{坏的"); assertTrue("登记丢了要知道", PictureLedger(store).lost)
            val again = PictureLedger(store); again.add(origin(b, emptySet())); assertTrue("补登记之后仍然记得丢过", PictureLedger(store).lost)
        } finally { dir.deleteRecursively(); store.delete() }
    }

    @Test fun sendingAPrivatePictureIsAlwaysAsked() {
        val o = origin(ByteArray(1), setOf(Holds.NOTIFICATION)); val e = ToolEffects.of("vision.look") { "" }
        val d = RemotePictures.ask(Decision(Verdict.DIRECT), e, o); assertEquals(Verdict.ASK, d.verdict); assertTrue(d.grants.isEmpty()); assertFalse(d.rememberable); assertTrue(d.note, "备用机" in d.note)
        assertTrue("再判断一次仍在同意的范围里", d.stillCovers(RemotePictures.ask(Decision(Verdict.DIRECT), e, o)))
        for (id in listOf("vision.look", "fs.share", "browser.upload", "social.post")) assertTrue(id, RemotePictures.sends(ToolEffects.of(id) { "" }))
        for (id in listOf("image.view", "image.edit", "fs.copy", "screen.read")) assertFalse(id, RemotePictures.sends(ToolEffects.of(id) { "" }))
        assertTrue(RemotePictures.sends(ToolEffects.of("web.call") { if (it == "upload") "files/a.png" else "" }))
    }

    @Test fun picturesFromTwoPhonesNeverShareAName() {
        fun n(id: String, seq: Long, mime: String = "image/jpeg") = RemoteRunTool.name("备用 机/..", id, seq, 1_700_000_000_000, mime)
        val all = listOf(n("aaa-111x", 1), n("aaa-111x", 2), n("bbb_222y", 1)); assertEquals(3, all.toSet().size)
        assertTrue(all[0], all.all { it.startsWith("files/devices/备用_机___/") && ".." !in it && it.endsWith(".jpg") }); assertTrue(n("a", 1, "image/png").endsWith(".png"))
    }
}
