package app.fds.plugin

import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class VisionBatchTest {
    private val dice = java.util.Random(11)
    /** 窗口不在左上角，画面缩了 2 倍。 */
    private val noise = Frame(200, 120, IntArray(24_000) { dice.nextInt() or (255 shl 24) }, 2f, 100, 40)
    private var epoch = 3; private var stop = false; private val shots = HashMap<Int, VisionSession.Shot>(); private var n = 0
    private val host = object : VisionSession.Host { override val stopped get() = stop; override fun shot(id: Int) = shots[id]; override fun epoch() = epoch; override fun moment(at: Long) = 5.0; override fun id() = ++n }
    private val v = VisionSession(host)
    private fun act(op: String, t: String) = v.act(op, Json.parseToJsonElement(t).jsonObject)!!
    private fun bad(op: String, t: String): String = try { act(op, t); "没有报错" } catch (e: VisionError) { assertTrue(e.message!!, e.message!!.startsWith("VISION/${e.code} ")); e.code }
    private fun open(t: String = "{}") = act("visionBatchOpen", t).jsonObject.getValue("id").jsonPrimitive.int
    private fun JsonObject.n(k: String) = getValue(k).jsonPrimitive.double

    @Test fun fortyFourAreasMatchReadingPixelsOneByOne() {
        shots[7] = VisionSession.Shot(noise, 3, System.nanoTime()); val b = open(); val areas = (0 until 44).map { i -> val l = 101 + i * 5; val t = 43 + i * 3; Frame.Area(l, t, l + 97, t + 55) }
        val jobs = areas.withIndex().joinToString(",") { (i, a) -> val at = "[${a.left},${a.top},${a.right},${a.bottom}]"
            if (i % 2 == 0) """{"key":"k$i","op":"columns","area":$at,"width":48,"height":28,"threshold":60}""" else """{"key":"k$i","op":"ratio","area":$at,"width":40,"height":20,"low":[10,0,30],"high":[200,255,180]}""" }
        val r = act("visionBatchRun", """{"batch":$b,"id":7,"jobs":[$jobs]}""").jsonObject; val l = r.getValue("results").jsonArray; assertEquals(44, l.size)
        assertEquals("[100,40,500,280]", r.getValue("bounds").toString()); assertEquals(7.0, r.n("frameId"), 0.0); assertEquals(3.0, r.n("epoch"), 0.0)
        for ((i, a) in areas.withIndex()) { val o = l[i].jsonObject; assertEquals("k$i", o.getValue("key").jsonPrimitive.content)
            if (i % 2 == 0) { val px = noise.pixels(a, 48, 28).map { it.toInt() and 255 }; val want = IntArray(48); for (p in 0 until 48 * 28) if (minOf(px[p * 4], px[p * 4 + 1], px[p * 4 + 2]) > 60) want[p % 48]++
                assertEquals(want.toList(), o.getValue("counts").jsonArray.map { it.jsonPrimitive.int }); assertEquals(want.sum().toDouble(), o.n("total"), 0.0) }
            else { val px = noise.pixels(a, 40, 20).map { it.toInt() and 255 }; val want = (0 until 800).count { px[it * 4] in 10..200 && px[it * 4 + 2] in 30..180 }; assertEquals(want.toDouble(), o.n("count"), 0.0); assertEquals(want / 800.0, o.n("ratio"), 1e-12) } }
    }

    @Test fun redAndBlueAreNotSwappedAndFindIsTheSame() {
        val f = Frame(40, 20, IntArray(800) { if (it % 40 < 20) 0xFF0000FF.toInt() else 0xFFFF0000.toInt() }, 2f, 10, 6); shots[1] = VisionSession.Shot(f, 3, 0); val b = open()
        val r = act("visionBatchRun", """{"batch":$b,"id":1,"jobs":[{"key":"f","op":"find","color":"#00f"},{"key":"red","op":"ratio","area":[10,6,90,46],"width":40,"height":20,"low":[200,0,0],"high":[255,9,9]},{"key":"none","op":"find","color":"#0f0"}]}""").jsonObject.getValue("results").jsonArray
        val h = r[0].jsonObject.getValue("hits").jsonArray.single().jsonObject; val o = f.find(0x0000FF, 24).single(); assertEquals(listOf(o.x, o.y, o.left, o.top, o.right, o.bottom, o.size), listOf("x", "y", "left", "top", "right", "bottom", "size").map { h.n(it).toInt() }); assertEquals(50, o.left)
        assertEquals(.5, r[1].jsonObject.n("ratio"), 0.0); assertTrue(r[2].jsonObject.getValue("hits").jsonArray.isEmpty())
    }

    @Test fun templatesAreFoundLikeThePlainFormula() {
        val g = IntArray(48 * 28) { dice.nextInt(256) }; val d = DoubleArray(9 * 7) { dice.nextInt(41) - 20.0 }; val mean = d.average(); val c = DoubleArray(63) { d[it] - mean }
        val m = VisionBatch.best(g, 48, 28, VisionBatch.Template(9, 7, c, sqrt(c.sumOf { it * it })))!!
        var top = -9.0; var at = 0 to 0
        for (y in 0..21) for (x in 0..39) { val w = List(63) { g[(y + it / 9) * 48 + x + it % 9].toDouble() }; val a = w.average(); var p = 0.0; var q = 0.0; for (i in 0 until 63) { p += (w[i] - a) * c[i]; q += (w[i] - a) * (w[i] - a) }
            val s = p / (sqrt(q) * sqrt(c.sumOf { it * it })); if (s > top + 1e-12) { top = s; at = x to y } }
        assertEquals(top, m.score, 1e-9); assertEquals(at, m.x to m.y)
        // 同样像的两处：取上面的，再取左边的；一个颜色的画面、一个颜色的模板比不出来，不会冒出不是数的结果
        val two = IntArray(12 * 6); for ((x, y) in listOf(7 to 3, 2 to 3, 9 to 1)) two[y * 12 + x] = 200
        val dot = VisionBatch.templates(Json.parseToJsonElement("""[{"key":"d","width":3,"height":3,"data":[0,0,0,0,1,0,0,0,0]},{"key":"flat","width":2,"height":2,"data":[5,5,5,5]}]"""))
        assertEquals(8 to 0, VisionBatch.best(two, 12, 6, dot.getValue("d"))!!.let { it.x to it.y }); two[1 * 12 + 9] = 0; assertEquals(1 to 2, VisionBatch.best(two, 12, 6, dot.getValue("d"))!!.let { it.x to it.y })
        assertNull(VisionBatch.best(IntArray(72) { 90 }, 12, 6, dot.getValue("d"))); assertNull(VisionBatch.best(two, 12, 6, dot.getValue("flat")))
    }

    @Test fun templateBoxesComeBackInScreenPixels() {
        // 在屏幕 (140,80) 放一个 3×3 点的十字，画面 2 倍缩小
        val px = IntArray(200 * 120) { 255 shl 24 }; for ((x, y) in listOf(1 to 0, 0 to 1, 1 to 1, 2 to 1, 1 to 2)) px[(20 + y) * 200 + 20 + x] = -1
        shots[2] = VisionSession.Shot(Frame(200, 120, px, 2f, 100, 40), 3, 0); val b = open("""{"templates":[{"key":"x","width":3,"height":3,"data":[0,1,0,1,1,1,0,1,0]}]}""")
        val m = act("visionBatchRun", """{"batch":$b,"id":2,"jobs":[{"key":"p","op":"ncc","area":[120,60,200,120],"width":40,"height":30,"templates":["x"]}]}""").jsonObject.getValue("results").jsonArray[0].jsonObject.getValue("matches").jsonArray[0].jsonObject
        assertEquals(1.0, m.n("score"), 1e-6); assertEquals(listOf(140.0, 80.0, 146.0, 86.0), m.getValue("box").jsonArray.map { it.jsonPrimitive.double })
    }

    @Test fun oneMistakeRefusesTheWholeBatch() {
        shots[1] = VisionSession.Shot(noise, 3, 0); val b = open("""{"templates":[{"key":"t","width":20,"height":20,"data":[${List(400) { it % 7 }.joinToString(",")}]}]}"""); val good = """{"key":"a","op":"ratio","area":[100,40,140,80],"width":4,"height":4,"low":[0,0,0],"high":[9,9,9]}"""
        fun run(j: String) = bad("visionBatchRun", """{"batch":$b,"id":1,"jobs":[$good,$j]}""")
        assertEquals("ARG", run(good)); assertEquals("ARG", run("""{"key":"b","op":"ratio","area":[99,40,140,80],"width":4,"height":4,"low":[0,0,0],"high":[9,9,9]}""")); assertEquals("ARG", run("""{"key":"b","op":"find","color":"#fff","area":[100,40,501,80]}"""))
        for (j in listOf("""{"key":"中","op":"find","color":"#fff"}""", """{"key":"b","op":"look"}""", """{"key":"b","op":"find","color":"red"}""", """{"key":"b","op":"find","color":"#fff","area":[100.5,40,140,80]}""", """{"key":"b","op":"find","color":"#fff","limit":129}""", """{"key":"b","op":"columns","area":[100,40,140,80],"width":4,"height":4}""",
            """{"key":"b","op":"columns","area":[100,40,140,80],"width":513,"height":4,"threshold":5}""", """{"key":"b","op":"ratio","area":[100,40,140,80],"width":4,"height":4,"low":[0,0],"high":[9,9,9]}""", """{"key":"b","op":"ncc","area":[100,40,140,80],"width":19,"height":30,"templates":["t"]}""", """{"key":"b","op":"ncc","area":[100,40,140,80],"width":30,"height":30,"templates":["zz"]}""", "5", """{"key":"b","op":"columns","area":[100,40,101,41],"width":4,"height":4,"threshold":5}""")) assertEquals(j, "ARG", run(j))
        assertEquals("LIMIT", run("""{"key":"b","op":"columns","area":[100,40,140,80],"width":512,"height":512,"threshold":5}""")); assertEquals("LIMIT", run("""{"key":"b","op":"ncc","area":[100,40,500,280],"width":300,"height":300,"templates":["t"]}"""))
        assertEquals("LIMIT", run((1..4).joinToString(",") { """{"key":"f$it","op":"find","color":"#fff"}""" } + ""","""+ """{"key":"f5","op":"find","color":"#fff"}""")); assertEquals("ARG", bad("visionBatchRun", """{"batch":$b,"id":1,"jobs":[]}""")); assertEquals("LIMIT", bad("visionBatchRun", """{"batch":$b,"id":1,"jobs":[${(1..65).joinToString(",") { """{"key":"f$it","op":"find","color":"#fff"}""" }}]}"""))
        for (t in listOf("""[{"key":"t","width":2,"height":2,"data":[1,2,3]}]""", """[{"key":"t","width":1,"height":1,"data":[null]}]""", """[{"key":"t","width":1,"height":1,"data":[1]},{"key":"t","width":1,"height":1,"data":[1]}]""", "7")) assertEquals(t, "ARG", bad("visionBatchOpen", """{"templates":$t}"""))
        // 说明里写的规模要放得下：22 组、每组两个 20×20 模板
        val many = (1..22).joinToString(",") { """{"key":"n$it","op":"ncc","area":[100,40,300,160],"width":48,"height":28,"templates":["t","t"]}""" }; assertEquals(22, act("visionBatchRun", """{"batch":$b,"id":1,"jobs":[$many]}""").jsonObject.getValue("results").jsonArray.size)
    }

    @Test fun oldFramesOtherAppsAndClosedHandlesAreRefused() {
        shots[1] = VisionSession.Shot(noise, 3, 0); val b = open(); val one = """{"key":"a","op":"find","color":"#fff"}"""; fun run(id: Int = 1, batch: Int = b) = bad("visionBatchRun", """{"batch":$batch,"id":$id,"jobs":[$one]}""")
        assertEquals("没有报错", run()); assertEquals("EXPIRED", run(99)); epoch = 4; assertEquals("CONTEXT", run()); epoch = 0; assertEquals("CONTEXT", run()); epoch = 3; stop = true; assertEquals("CANCELLED", run()); stop = false
        val c = open(); assertEquals("LIMIT", bad("visionBatchOpen", "{}")); act("visionBatchClose", """{"batch":$c}"""); act("visionBatchClose", """{"batch":$c}"""); assertEquals("CLOSED", run(batch = c)); val d = open(); v.close(); assertEquals("CLOSED", run(batch = d)); assertEquals("CLOSED", run())
        val i = act("visionInfo", "{}").jsonObject; assertEquals("[\"batch\",\"detect\",\"track\",\"dataset\",\"train\",\"motion\"]", i.getValue("features").toString()); assertEquals(64.0, i.getValue("limits").jsonObject.n("jobs"), 0.0); assertNull(v.act("find", JsonObject(emptyMap())))
    }
}
