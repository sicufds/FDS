package app.fds.plugin

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** 认东西、跨帧跟着、攒训练图。模型用固定的数字代替，真的模型在设备测试里。 */
class VisionModelTest {
    private var epoch = 3; private val shots = HashMap<Int, VisionSession.Shot>(); private val pictures = HashMap<Int, Frame>(); private var n = 0; private var model: ModelRunner.Model? = null
    private var answer = ModelRunner.Out("output0", "float32", longArrayOf(1, 5, 1), ByteArray(20)); private var given: TensorIn? = null
    private val home = Files.createTempDirectory("fds-set").toFile()
    private val v = VisionSession(object : VisionSession.Host { override val stopped = false; override fun shot(id: Int) = shots[id]; override fun epoch() = epoch; override fun moment(at: Long) = at / 1e6 - 1000; override fun id() = ++n
        override fun picture(id: Int) = pictures[id]; override fun model(id: Int) = model; override fun infer(m: ModelRunner.Model, x: TensorIn): List<ModelRunner.Out> { given = x; return listOf(answer) }
        override fun folder(path: String) = File(home, path); override fun encode(f: Frame) = byteArrayOf(1, 2, 3) })
    private fun act(op: String, t: String) = v.act(op, Json.parseToJsonElement(t).jsonObject)!!
    private fun bad(op: String, t: String): String = try { act(op, t); "没有报错" } catch (e: VisionError) { assertTrue(e.message!!.startsWith("VISION/${e.code} ")); e.code }
    private fun JsonObject.n(k: String) = getValue(k).jsonPrimitive.double
    private fun JsonObject.box() = getValue("box").jsonArray.map { it.jsonPrimitive.double }
    private fun out(shape: List<Long>, d: List<Number>, type: String = "float32") = ModelRunner.Out("output0", type, shape.toLongArray(), ByteBuffer.allocate(d.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { b -> d.forEach { b.putFloat(it.toFloat()) } }.array())
    private fun net(vararg s: Long, out: List<String> = listOf("output0")) = ModelRunner.Model(1, listOf(Spec("images", "float32", s)), out.map { Spec(it, "float32", longArrayOf(1, 6, -1)) })
    /** 每行一个候选，按 [1, 几项, 数量] 排。 */
    private fun rows(vararg r: List<Number>) = out(listOf(1L, r[0].size.toLong(), r.size.toLong()), r[0].indices.flatMap { k -> r.map { it[k] } })
    private fun detect(o: String = "{}") = act("visionDetect", """{"model":1,"id":1,"options":${layout(o)}}""").jsonObject
    /** 候选只有一两个时，从形状看不出哪边是数量，所以写明。 */
    private fun layout(o: String) = if ("layout" in o || !o.startsWith("{") || "xyxy" in o) o else o.replaceFirst("{", """{"layout":"BCN"""" + if (o == "{}") "" else ",")
    private fun items(o: String = "{}") = detect(o).getValue("items").jsonArray.map { it.jsonObject }
    private val wide = Frame(1320, 600, IntArray(1320 * 600) { 255 shl 24 }, 2f, 100, 40)

    @Test fun boxesComeBackToTheRightPlaceOnTheScreen() {
        shots[1] = VisionSession.Shot(wide, 3, 5); model = net(1, 3, 640, 640); answer = rows(listOf(320, 319.5, 320, 145.5, .1, .9))
        val r = detect(); val t = r.getValue("transform").jsonObject; assertEquals("[100,40,2740,1240]", t.getValue("area").toString()); assertEquals("[640,291]", t.getValue("resized").toString()); assertEquals("[0,174,0,175]", t.getValue("padding").toString())
        val i = r.getValue("items").jsonArray.single().jsonObject; for ((a, b) in listOf(760.0, 340.0, 2080.0, 940.0) zip i.box()) assertEquals(a, b, 1.0); assertEquals(1.0, i.n("classId"), 0.0); assertEquals(.9, i.n("score"), 1e-4); assertEquals(1420.0, i.n("x"), 1.0); assertEquals(640.0, i.n("y"), 1.0)
        // 归一化的、另一种排法、带存在概率的、已经去过重的：同一个框
        answer = out(listOf(1, 1, 6), listOf(.5, 319.5 / 640, .5, 145.5 / 640, .1, .9)); assertEquals(i.box(), items("""{"units":"normalized","layout":"BNC"}""").single().box())
        answer = rows(listOf(320, 319.5, 320, 145.5, .5, .2, .8)); items("""{"head":"objectness"}""").single().let { assertEquals(i.box(), it.box()); assertEquals(.4, it.n("score"), 1e-4) }
        answer = out(listOf(1, 2, 6), listOf(160, 246.75, 480, 392.25, .7, 3, 160, 246.75, 480, 392.25, .6, 3)); assertEquals(listOf(i.box(), i.box()), items("""{"head":"xyxy"}""").map { it.box() })
    }

    @Test fun sameThingOnceDifferentThingsBoth() {
        shots[1] = VisionSession.Shot(Frame(640, 640, IntArray(640 * 640)), 3, 5); model = net(1, 3, 640, 640)
        answer = rows(listOf(100, 100, 50, 50, .6, 0), listOf(102, 100, 50, 50, .9, 0), listOf(100, 100, 50, 50, 0, .5), listOf(400, 400, 50, 50, .35, 0), listOf(500, 400, 50, 50, .2, 0), listOf(Float.NaN, 1, 1, 1, .9, 0), listOf(300, 300, 0, 9, .9, 0))
        assertEquals(listOf(.9 to 0.0, .5 to 1.0, .35 to 0.0), items().map { it.n("score") to it.n("classId") }); assertEquals(4, items("""{"iou":1}""").size)
        val r = detect("""{"limit":1}"""); assertEquals("true", r.getValue("truncated").toString()); assertEquals(1, r.getValue("items").jsonArray.size); assertEquals("[]", detect("""{"threshold":0.95}""").getValue("items").toString())
    }

    @Test fun thePictureIsPaddedNotStretched() {
        // 左红右蓝，2×1，放进 4×4：上下各补一行半的灰（多的在下面）
        shots[1] = VisionSession.Shot(Frame(2, 1, intArrayOf(0xFF0000FF.toInt(), 0xFFFF0000.toInt())), 3, 5); model = net(1, 3, 4, 4); answer = rows(listOf(2, 2, 2, 2, .9)); detect("""{"pad":51}""")
        fun values(): List<Float> { val t = given!!; assertEquals(listOf(1L, 3L, 4L, 4L), t.shape.toList()); val b = ByteBuffer.allocate(t.size).order(ByteOrder.LITTLE_ENDIAN); t.write(b); b.rewind(); return b.asFloatBuffer().let { f -> List(48) { f.get() } } }
        val g = List(4) { .2f }; assertEquals(g + List(2) { listOf(1f, 1f, 0f, 0f) }.flatten() + g + g + List(8) { 0f } + g + g + List(2) { listOf(0f, 0f, 1f, 1f) }.flatten() + g, values())
        detect("""{"order":"bgr","range":[0,255],"pad":0}"""); assertEquals(255f, values()[6]); assertEquals(0f, values()[4])
    }

    @Test fun wrongModelsAreExplained() {
        shots[1] = VisionSession.Shot(wide, 3, 5); fun code(o: String = "{}") = bad("visionDetect", """{"model":1,"id":1,"options":${layout(o)}}""")
        assertEquals("MODEL_CLOSED", code())
        model = net(1, 3, 640, 640); answer = rows(listOf(1, 1, 1, 1, 7)); assertEquals("FORMAT", code()); answer = rows(listOf(1, 1, 1, 1, .5)); assertEquals("FORMAT", code("""{"classes":6}""")); assertEquals("FORMAT", code("""{"head":"xyxy"}"""))
        answer = out(listOf(1, 5, 80, 80), List(1) { 0 }); assertEquals("FORMAT", code())
        for (o in listOf("""{"threshold":2}""", """{"head":"yolo"}""", """{"output":"zz"}""", """{"width":320}""", """{"limit":0}""", """{"area":[0,0,10,10]}""", "7")) assertEquals(o, "ARG", code(o))
        model = net(1, 3, 640, 640, out = listOf("a", "output0")); assertEquals("ARG", code()); model = net(1, 640, 640, 3); assertEquals("FORMAT", code())
        model = net(1, 3, 640, 640); answer = rows(listOf(1, 1, 1, 1, .5)); epoch = 4; assertEquals("CONTEXT", code()); assertEquals("EXPIRED", bad("visionDetect", """{"model":1,"id":9}"""))
        // 剪下来的图不管画面换没换
        pictures[9] = wide; assertEquals(null, act("visionDetect", """{"model":1,"id":9,"options":{"layout":"BCN"}}""").jsonObject["epoch"])
    }

    private fun frame(id: Int, ms: Int, e: Int = 3) { shots[id] = VisionSession.Shot(Frame(500, 500, IntArray(250_000)), e, ms * 1_000_000L) }
    private fun follow(t: Int, id: Int, vararg at: Triple<Int, Int, Int>, more: String = "") = act("visionTrackUpdate", """{"tracker":$t,"id":$id$more,"items":[${at.joinToString(",") { (x, y, c) -> """{"box":[${x - 10},${y - 10},${x + 10},${y + 10}],"classId":$c,"score":0.8}""" }}]}""").jsonObject.getValue("tracks").jsonArray.map { it.jsonObject }
    private fun open(o: String = "{}") = act("visionTrackOpen", """{"options":$o}""").jsonObject.getValue("id").jsonPrimitive.int

    @Test fun theSameThingKeepsItsNumber() {
        val t = open(); for (i in 0..12) frame(i, 1000 + i * 100)
        assertEquals(listOf(1.0, 2.0), follow(t, 0, Triple(100, 100, 0), Triple(130, 100, 1)).map { it.n("id") })
        // 走近了，不同类也不会串
        follow(t, 1, Triple(118, 100, 1), Triple(110, 100, 0)).let { l -> assertEquals(listOf(110.0, 118.0), l.map { it.n("x") }); assertEquals(50.0, l[0].n("vx"), .1) }
        val r = follow(t, 2, Triple(120, 100, 0), more = ""","predictMs":100"""); assertEquals(75.0, r[0].n("vx"), .1); assertEquals("[127.5,100.0]", r[0].getValue("predictedCenter").toString()); assertEquals("coasting", r[1].getValue("state").jsonPrimitive.content); assertEquals(100.0, r[1].n("missedMs"), .1); assertEquals(100.0, r[1].n("lastSeen"), .1)
        // 挡住 200 毫秒还是它，挡久了再出来就是新的
        follow(t, 3); assertEquals(1.0, follow(t, 4, Triple(136, 100, 0)).first { it.n("classId") == 0.0 }.n("id"), 0.0)
        for (i in 5..8) follow(t, i); assertEquals(listOf(3.0), follow(t, 9, Triple(140, 100, 0)).map { it.n("id") })
        assertEquals("ORDER", bad("visionTrackUpdate", """{"tracker":$t,"id":9,"items":[]}""")); assertEquals("ORDER", bad("visionTrackUpdate", """{"tracker":$t,"id":3,"items":[]}""")); assertEquals("ARG", bad("visionTrackUpdate", """{"tracker":$t,"id":10,"frameId":9,"items":[]}"""))
        // 换了应用：从头来，编号不重复；旧画面的不收
        frame(20, 3000, 4); assertEquals("CONTEXT", bad("visionTrackUpdate", """{"tracker":$t,"id":20,"items":[]}""")); epoch = 4; assertEquals(listOf(4.0), follow(t, 20, Triple(140, 100, 0)).map { it.n("id") })
        act("visionTrackClose", """{"tracker":$t}"""); act("visionTrackClose", """{"tracker":$t}"""); assertEquals("CLOSED", bad("visionTrackUpdate", """{"tracker":$t,"id":10,"items":[]}""")); open(); open(); assertEquals("LIMIT", bad("visionTrackOpen", "{}"))
    }

    @Test fun aMovingCameraIsNotAMovingThing() { val t = open(); frame(1, 0); frame(2, 100); follow(t, 1, Triple(100, 100, 0)); assertEquals(0.0, follow(t, 2, Triple(80, 100, 0), more = ""","shift":[-20,0]""")[0].n("vx"), 0.0) }

    @Test fun picturesAreCollectedAndPacked() {
        fun open(p: String, c: String) = act("visionSetOpen", """{"path":"$p","classes":$c}""").jsonObject
        fun add(s: Int, id: Int, b: String) = act("visionSetAdd", """{"set":$s,"id":$id,"boxes":$b}""").jsonObject
        shots[1] = VisionSession.Shot(Frame(200, 100, IntArray(20_000), 2f, 100, 40), 3, 0); pictures[2] = Frame(10, 10, IntArray(100)); val s = open("a", """["船","飞机"]""").getValue("id").jsonPrimitive.int; val d = File(home, "a")
        // 超出画面的裁掉，完全在外面的不要
        assertEquals("""{"count":1,"boxes":2,"number":1}""", add(s, 1, """[{"box":[200,90,300,140],"name":"飞机"},{"box":[0,0,140,60],"classId":0},{"box":[0,0,90,30],"classId":0}]""").toString())
        assertEquals("1 0.375000 0.375000 0.250000 0.250000\n0 0.050000 0.050000 0.100000 0.100000\n", File(d, "labels/000001.txt").readText()); assertEquals(3L, File(d, "images/000001.jpg").length())
        for (b in listOf("""[{"box":[1,1,9,9]}]""", """[{"box":[1,1,9,9],"name":"车"}]""", """[{"box":[1,1,9,9],"classId":2}]""", """[{"box":[9,1,1,9],"classId":0}]""", "7")) assertEquals(b, "ARG", bad("visionSetAdd", """{"set":$s,"id":1,"boxes":$b}"""))
        assertEquals("ARG", bad("visionSetPack", """{"set":$s}""")); repeat(59) { add(s, 2, "[]") }
        // 停了再来：接着攒；类只能往后加
        v.close(); assertEquals("ARG", bad("visionSetOpen", """{"path":"a","classes":["飞机","船"]}""")); val again = open("a", """["船","飞机","车"]"""); assertEquals(60, again.getValue("count").jsonPrimitive.int); val k = again.getValue("id").jsonPrimitive.int
        assertEquals(61, add(k, 1, """[{"box":[200,90,300,140],"name":"车"}]""").getValue("count").jsonPrimitive.int); val p = act("visionSetPack", """{"set":$k}""").jsonObject; assertEquals(51.0, p.n("train"), 0.0); assertEquals(10.0, p.n("val"), 0.0)
        ZipFile(File(d, "fds-yolo.zip")).use { z -> val l = z.entries().toList().map { it.name }; assertTrue("$l", "images/val/000041.jpg" in l && "labels/val/000050.txt" in l && "images/train/000061.jpg" in l && "train.py" in l && "说明.txt" in l); assertTrue(z.getInputStream(z.getEntry("data.yaml")).readBytes().decodeToString().contains("  2: \"车\"")) }
        File(home, "b").mkdirs(); File(home, "b/x.txt").writeText("别的东西"); assertEquals("ARG", bad("visionSetOpen", """{"path":"b","classes":["船"]}""")); assertEquals("ARG", bad("visionSetOpen", """{"path":"c","classes":[]}""")); home.deleteRecursively()
    }
}
