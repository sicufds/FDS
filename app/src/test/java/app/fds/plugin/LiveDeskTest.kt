package app.fds.plugin

import app.fds.core.cage.CageGate
import app.fds.core.command.FdsCommand
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 图片这一半：不需要手机就能核对的部分。画面和权限在设备测试里。 */
class LiveDeskTest {
    private class Hands : LiveDesk.Hands {
        val steps = ArrayList<String>(); val given = HashMap<String, ByteArray>(); var answer: (String, JsonObject) -> Pair<Boolean, String> = { _, _ -> false to "没有" }
        override val stopped = false
        override fun open(scale: Float): LiveScreen = throw IllegalStateException("你没有同意共享屏幕。")
        override fun verdict(tool: String) = CageGate.Decision(CageGate.Verdict.DENY, "不行")
        override fun step(tool: String, args: JsonObject): Pair<Boolean, String> { steps.add("$tool $args"); return answer(tool, args) }
        override fun give(name: String, data: ByteArray) { given[name] = data }
        override fun say(text: String) {}
        var marked: (List<Marks.Box>) -> List<Marks.Box>? = { it }
        override fun mark(f: Frame, names: List<String>, start: List<Marks.Box>) = marked(start)
        override fun <T> within(block: () -> T): T = block()
    }
    private val hands = Hands(); private val desk = LiveDesk("local:plugin:x", hands)
    private fun ask(t: String) = desk.run(Json.parseToJsonElement(t).jsonObject)
    private fun ok(t: String) = ask(t).let { assertTrue(it.second, it.first); Json.parseToJsonElement(it.second) }
    private fun no(t: String) = ask(t).let { assertFalse(it.second, it.first); it.second }
    /** 40×20，左半红右半蓝，缩了 2 倍，所以对外是 80×40。 */
    private val pic = desk.keep(Frame(40, 20, IntArray(800) { if (it % 40 < 20) 0xFF0000FF.toInt() else 0xFFFF0000.toInt() }, 2f))

    @Test fun picturesAnswerInScreenPixels() {
        assertEquals("#ff0000", ok("""{"op":"color","id":$pic,"x":0,"y":0}""").jsonPrimitive.content); assertEquals("#0000ff", ok("""{"op":"color","id":$pic,"x":41,"y":39}""").jsonPrimitive.content)
        assertEquals("null", ok("""{"op":"color","id":$pic,"x":80,"y":0}""").toString())
        val h = ok("""{"op":"find","id":$pic,"color":"#00F"}""").jsonArray.single().jsonObject; assertEquals(listOf(40, 0, 80, 40, 1600), listOf("left", "top", "right", "bottom", "size").map { h.getValue(it).jsonPrimitive.int })
        val cut = ok("""{"op":"cut","id":$pic,"area":[30,0,50,20]}""").jsonObject; assertEquals(20, cut.getValue("width").jsonPrimitive.int); val id = cut.getValue("id").jsonPrimitive.int
        assertEquals(30, ok("""{"op":"match","id":$pic,"picture":$id,"like":0.99}""").jsonArray[0].jsonObject.getValue("left").jsonPrimitive.int)
        val p = ok("""{"op":"pixels","id":$pic,"area":[0,0,80,40],"width":2,"height":1}""").jsonObject
        assertEquals(listOf(255, 0, 0, 255, 0, 0, 255, 255), hands.given.getValue(p.getValue("data").jsonPrimitive.content).map { it.toInt() and 255 })
        ok("""{"op":"drop","id":$id}"""); assertTrue(no("""{"op":"color","id":$id,"x":0,"y":0}""").contains("cut"))
    }

    @Test fun boxesDrawnByHandComeBackInScreenPixels() {
        hands.marked = { s -> s + Marks.Box(20f, 0f, 40f, 10f, 1) }; val r = ok("""{"op":"mark","id":$pic,"names":["甲","乙"],"boxes":[{"box":[10,20,30,40],"name":"甲"}]}""").jsonArray.map { it.jsonObject }
        assertEquals("[10,20,30,40]", r[0].getValue("box").toString()); assertEquals("甲", r[0].getValue("name").jsonPrimitive.content); assertEquals("[40,0,80,20]", r[1].getValue("box").toString()); assertEquals("乙", r[1].getValue("name").jsonPrimitive.content); assertEquals(60, r[1].getValue("x").jsonPrimitive.int)
        assertEquals(null, ok("""{"op":"mark","id":$pic,"names":[]}""").jsonArray[0].jsonObject["name"]); hands.marked = { null }; assertEquals("null", ok("""{"op":"mark","id":$pic,"names":[]}""").toString())
        assertTrue(no("""{"op":"mark","id":$pic,"names":["甲","甲"]}""").contains("不能重复")); assertTrue(no("""{"op":"mark","id":$pic,"names":["甲"],"boxes":[{"box":[1,1,5,5],"name":"丙"}]}""").contains("丙"))
    }

    @Test fun mistakesAreExplained() {
        assertTrue(no("""{"op":"find","id":$pic,"color":"红色"}""").contains("#ff3b30")); assertTrue(no("""{"op":"find","id":$pic,"color":"#fff","area":[1,2]}""").contains("四个数字"))
        assertTrue(no("""{"op":"find","id":$pic,"color":"#fff","area":[9,0,3,5]}""").contains("右边要比左边大")); assertTrue(no("""{"op":"next"}""").contains("watch()"))
        assertTrue(no("""{"op":"match","id":$pic}""").contains("不见了")); assertTrue(no("""{"op":"cut","id":$pic}""").contains("剪哪一块")); assertTrue(no("""{"op":"cut","id":$pic,"area":[900,900,950,950]}""").contains("外面"))
        assertEquals("你没有同意共享屏幕。", no("""{"op":"open"}""")); assertTrue(no("""{"op":"open","scale":20}""").contains("1 到 8")); assertTrue(no("""{"op":"pixels","id":$pic,"width":9000,"height":9000}""").contains("400 万"))
        repeat(499) { desk.keep(Frame(1, 1, IntArray(1))) }; assertTrue(no("""{"op":"cut","id":$pic,"area":[0,0,10,10]}""").contains("drop"))
    }

    @Test fun filesGoThroughTheSamePermissionSteps() {
        hands.answer = { t, _ -> if (t == "fs.picture_read") true to """{"picture":$pic}""" else false to "你没有允许" }
        assertEquals(80, ok("""{"op":"load","path":"/sdcard/Pictures/a.png"}""").jsonObject.getValue("width").jsonPrimitive.int)
        assertEquals("你没有允许", no("""{"op":"save","id":$pic,"path":"/sdcard/b.png"}"""))
        assertEquals(listOf("""fs.picture_read {"path":"/storage/emulated/0/Pictures/a.png"}""", """fs.picture_write {"path":"/storage/emulated/0/b.png","picture":"$pic"}"""), hands.steps)
        // 图片文件算手机文件，看屏幕算屏幕；没写明的用不了
        val m = PluginManifest("x", "a", "b", 1, emptySet(), emptySet()); for ((t, w) in listOf("screen.watch" to "屏幕", "fs.picture_read" to "手机文件", "fs.picture_write" to "手机文件")) assertTrue(t, m.refuse(t, JsonObject(emptyMap()))!!.contains(w))
    }

    @Test fun theScaleTravelsWithThePicture() {
        fun part(type: String, data: ByteArray) = ByteArrayOutputStream().also { o -> DataOutputStream(o).run { writeInt(data.size); val b = type.toByteArray() + data; write(b); writeInt(CRC32().apply { update(b) }.value.toInt()) } }.toByteArray()
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + part("IHDR", ByteArray(13)) + part("IDAT", ByteArray(50)) + part("IEND", ByteArray(0))
        val with = PngScale.write(png, 2f); assertEquals(2f, PngScale.read(with)); assertEquals(1f, PngScale.read(png)); assertEquals(png.takeLast(12), with.takeLast(12)); assertEquals(1f, PngScale.read(ByteArray(40))); assertEquals(1f, PngScale.read(png.copyOf(30)))
        val added = with.copyOfRange(png.size - 12, with.size - 12); assertEquals(part("tEXt", "fds-scale\u00002.0".toByteArray()).toList(), added.toList())
    }

    @Test fun aQuickTapIsOnlyForPoints() {
        val seen = ArrayList<String>(); val c = FdsCommand({ t, a -> seen.add("$t $a"); true to """{"tapped":true}""" })
        assertTrue(c.run("fds screen tap 500,800 --quick").first); assertTrue(c.run("fds screen tap 500,800").first); assertFalse(c.run("fds screen tap 确定 --quick").first)
        assertEquals(listOf("""screen.tap_point {"x":500,"y":800,"quick":true}""", """screen.tap_point {"x":500,"y":800}"""), seen)
    }

    @Test fun aSwipeCanBeQuickAndTimed() {
        val seen = ArrayList<String>(); val c = FdsCommand({ t, a -> seen.add("$t $a"); true to """{"swiped":true}""" })
        for (x in listOf("", " --quick", " --quick --ms 40", " --ms=800")) assertTrue(c.run("fds screen swipe 540,1200 740,1200$x").first)
        val p = """screen.swipe {"x1":540,"y1":1200,"x2":740,"y2":1200"""
        assertEquals(listOf("$p}", "$p,\"quick\":true}", "$p,\"duration_ms\":40,\"quick\":true}", "$p,\"duration_ms\":800}"), seen)
        for (x in listOf("--ms 5", "--ms 2000", "--ms 快")) assertFalse(c.run("fds screen swipe 540,1200 740,1200 $x").first); assertEquals(4, seen.size)
    }
}
