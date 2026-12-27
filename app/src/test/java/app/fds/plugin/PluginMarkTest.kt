package app.fds.plugin

import app.fds.tools.dev.GitHub
import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** 标框、插件自己存的东西、挑图。界面和真的手指在设备测试里。 */
class PluginMarkTest {
    @Test fun fingersDrawAndTapsRemove() {
        val m = Marks(100, 50); fun drag(x: Float, y: Float, a: Float, b: Float, k: Int = 0) { m.down(x, y); m.move(a, b, k); assertNotNull(m.going); m.up(a, b, k, 5f); assertNull(m.going) }
        fun all() = m.list.map { listOf(it.l, it.t, it.r, it.b, it.kind.toFloat()) }
        // 从哪个角开始拖都行，拖到外面算到边上
        drag(40f, 30f, 10f, 5f); drag(80f, 20f, 300f, -9f, 1); assertEquals(listOf(listOf(10f, 5f, 40f, 30f, 0f), listOf(80f, 0f, 100f, 20f, 1f)), all())
        // 套着的：点到的是小的那个；点空白处、拖成一条线都不加
        drag(15f, 10f, 25f, 20f); drag(20f, 15f, 21f, 15f); assertEquals(2, m.list.size); drag(60f, 40f, 61f, 40f); drag(60f, 40f, 90f, 40.5f); assertEquals(2, m.list.size)
        m.down(1f, 1f); m.move(30f, 30f, 0); m.cancel(); assertNull(m.going); assertEquals(2, m.list.size)
    }

    @Test fun aPluginKeepsItsNotes() {
        val d = Files.createTempDirectory("fds-store").toFile(); val f = File(d, "store.json"); var now = 10_000L; fun open() = PluginStore(f) { now }
        open().let { s -> assertEquals(JsonNull, s.get("最好")); s.set("最好", JsonPrimitive(12)); s.set("设置", Json.parseToJsonElement("""{"快":true}""")); assertFalse("一秒里只写一次", "设置" in f.readText()); s.flush(); assertTrue("设置" in f.readText()) }
        open().let { s -> assertEquals(listOf("最好", "设置"), s.keys()); assertEquals("""{"快":true}""", s.get("设置").toString()); now += 2_000; s.set("最好", JsonNull); assertEquals(listOf("设置"), s.keys()); assertFalse("最好" in f.readText())
            assertTrue(runCatching { s.set("大", JsonPrimitive("x".repeat(PluginStore.MAX))) }.exceptionOrNull() is IllegalArgumentException); assertEquals(listOf("设置"), s.keys()); assertTrue(runCatching { s.set("", JsonPrimitive(1)) }.isFailure)
            // 反复改同一个，不会越算越大
            repeat(50) { now += 2_000; s.set("块", JsonPrimitive("y".repeat(100_000))) }; assertEquals(2, s.keys().size) }
        f.writeText("坏了{"); assertTrue(open().keys().isEmpty()); assertTrue(File(d, "store.json.bad").isFile); d.deleteRecursively()
    }

    @Test fun picturesCanBeCheckedFixedAndPutAside() {
        val d = File(Files.createTempDirectory("fds-set").toFile(), "a"); val s = VisionSet.open(d, listOf("船", "飞机")); val f = Frame(100, 50, IntArray(5000)); fun l(t: String) = Json.parseToJsonElement(t).jsonArray
        val one = l("""[{"box":[10,5,30,25],"name":"飞机"}]""")
        repeat(12) { i -> s.add(f, if (i == 3) JsonArray(emptyList()) else one) { byteArrayOf(i.toByte()) } }; assertEquals(12, s.last); assertEquals(4 to 0, s.numbers()[3]); assertEquals(1.toByte(), s.raw(2)[0])
        s.boxes(1, 200, 100).single().let { assertEquals(listOf(20.0, 10.0, 60.0, 50.0, 1.0), listOf(it.l, it.t, it.r, it.b, it.kind.toDouble()).map { v -> Math.round(v * 100) / 100.0 }) }
        assertEquals(2, s.fix(4, f, l("""[{"box":[0,0,9,9],"name":"船"},{"box":[1,1,9,9],"name":"飞机"}]"""))); assertEquals(4 to 2, s.numbers()[3]); assertTrue(runCatching { s.fix(4, f, l("""[{"box":[0,0,9,9],"name":"车"}]""")) }.isFailure); assertEquals(2, s.boxes(4, 10, 10).size)
        s.remove(12); s.remove(2); assertEquals(10, s.count); assertFalse(2 in s.numbers().map { it.first }); assertTrue(File(d, "removed/000002.jpg").isFile && File(d, "removed/000002.txt").isFile); assertEquals("ARG", (runCatching { s.remove(2) }.exceptionOrNull() as VisionError).code)
        // 挪走的编号不再用，免得和挪回来的撞上；打包也不算它
        val again = VisionSet.open(d, listOf("船", "飞机")); again.add(f, one) { byteArrayOf(9) }; assertEquals(13, again.last); assertEquals(11, again.pack().let { it.train + it.check }); d.parentFile!!.deleteRecursively()
    }

    @Test fun onlyTheNamedFilesAreSubmitted() {
        val c = GitHub.Changes(listOf("app/a.kt", "app/ab.kt", "docs/x.md"), listOf("app/a/new.kt"), listOf("tools/old.py")); assertEquals(c.all, c.only(emptyList()).all)
        assertEquals(listOf("app/a.kt", "app/ab.kt", "app/a/new.kt"), c.only(listOf("/app/")).all); assertEquals(listOf("app/a/new.kt"), c.only(listOf("app/a")).all); assertEquals(listOf("docs/x.md", "tools/old.py"), c.only(listOf("docs/x.md", " tools ")).all); assertTrue(c.only(listOf("doc")).all.isEmpty()); assertTrue(c.only(listOf(" ")).all.isEmpty())
    }
}
