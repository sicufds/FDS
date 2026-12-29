package app.fds.plugin

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** 手机上训练的前后两头：大小、数据、进度、打分。真的训练在设备测试里。 */
class VisionTrainTest {
    private val home = Files.createTempDirectory("fds-train").toFile(); private var stop = false; private var power = 100; private var n = 0; private val said = ArrayList<String>(); private val holds = ArrayList<Boolean>()
    private var given = ByteArray(0); private var asked = ""; private var looks = ArrayDeque<String>(); private var finished = 0; private var taken = 0
    private fun at(state: String, step: Int, sec: Int = 60, why: String = "") = """{"state":"$state","why":"$why","step":$step,"steps":800,"loss":1.5,"seconds":$sec,"hot":false}"""
    private val gymnasium = object : VisionTrain.Gym { override fun start(data: File, options: String) { given = data.readBytes(); asked = options }; override fun look() = Json.parseToJsonElement(if (looks.size > 1) looks.removeFirst() else looks.first()).jsonObject; override fun finish() { finished++ }; override fun take() = ByteArray(5).also { taken++ } }
    private val v = VisionSession(object : VisionSession.Host { override val stopped get() = stop; override fun shot(id: Int): VisionSession.Shot? = null; override fun epoch() = 1; override fun moment(at: Long) = 0.0; override fun id() = ++n
        override fun folder(path: String) = File(home, path); override fun open(raw: ByteArray) = Frame(100, 50, IntArray(5000)); override val gym get() = gymnasium; override fun say(text: String) { said.add(text) }; override fun scratch() = File(home, "scratch.bin"); override fun battery() = power; override fun awake(on: Boolean) { holds.add(on) }
        override fun shrink(raw: ByteArray, w: Int, h: Int) = VisionTrain.Small(byteArrayOf(raw[0], 9, 9), 50, 25)
        override fun <T> trying(file: File, block: (ModelRunner.Model) -> T) = block(ModelRunner.Model(1, listOf(Spec("images", "float32", longArrayOf(1, 3, 320, 640))), listOf(Spec("output0", "float32", longArrayOf(1, 6, 20)))))
        // 每张都说：中间偏左有一个第 1 类；右边多认一个第 0 类
        override fun infer(m: ModelRunner.Model, x: TensorIn): List<ModelRunner.Out> { val d = FloatArray(120); fun put(i: Int, vararg f: Float) = f.forEachIndexed { k, e -> d[k * 20 + i] = e }
            put(0, 128f, 96f, 128f, 128f, 0f, .9f); put(1, 500f, 200f, 60f, 60f, .8f, 0f)
            return listOf(ModelRunner.Out("output0", "float32", longArrayOf(1, 6, 20), ByteBuffer.allocate(480).order(ByteOrder.LITTLE_ENDIAN).also { b -> d.forEach(b::putFloat) }.array())) } })
    private fun act(op: String, t: String) = v.act(op, Json.parseToJsonElement(t).jsonObject)!!.jsonObject
    private fun bad(op: String, t: String): String = try { act(op, t); "没有报错" } catch (e: VisionError) { e.code }
    private fun JsonObject.i(k: String) = getValue(k).jsonPrimitive.int

    private fun set(name: String, count: Int): Int { val s = VisionSet.open(File(home, name), listOf("甲", "乙")); repeat(count) { i -> s.add(Frame(100, 50, IntArray(5000)), Json.parseToJsonElement(if (i % 7 == 6) "[]" else """[{"box":[10,5,30,25],"name":"乙"}]""").jsonArray) { byteArrayOf(i.toByte()) } }
        return act("visionSetOpen", """{"path":"$name","classes":["甲","乙"]}""").i("id") }

    @Test fun sizesFitTheScreenAndTheModule() {
        fun size(o: String, w: Int, h: Int) = VisionTrain.plan(Json.parseToJsonElement(o), w, h, 160).let { assertEquals(0, it.width % 64 + it.height % 32); "${it.width}x${it.height}" }
        assertEquals("640x288", size("{}", 1200, 540)); assertEquals("320x640", size("{}", 540, 1200)); assertEquals("640x640", size("{}", 500, 500)); assertEquals("256x128", size("""{"size":256}""", 1200, 540)); assertEquals("64x960", size("""{"size":960}""", 20, 1200))
        fun steps(n: Int, o: String = "{}") = VisionTrain.plan(Json.parseToJsonElement(o), 9, 9, n).steps
        assertEquals(listOf(600, 800, 2000, 50), listOf(steps(20), steps(160), steps(5000), steps(20, """{"steps":50}""")))
        for (o in listOf("""{"size":100}""", """{"steps":1.5}""", """{"minutes":0}""", "7")) assertEquals(o, "ARG", (runCatching { VisionTrain.plan(Json.parseToJsonElement(o), 9, 9, 20) }.exceptionOrNull() as VisionError).code)
        assertNull(VisionTrain.left(5, 800, 60)); assertEquals(180L, VisionTrain.left(200, 800, 60)); assertEquals("3 分钟", VisionTrain.words(180)); assertEquals("45 秒", VisionTrain.words(45))
    }

    @Test fun aWholeRun() {
        val s = set("a", 50); looks = ArrayDeque(listOf(at("run", 100), at("done", 800, 480))); val r = act("visionSetTrain", """{"set":$s}"""); assertEquals(listOf(600, 640, 320, 40, 10), listOf("steps", "width", "height", "train", "val").map { r.i(it) }); assertFalse(File(home, "scratch.bin").exists()); assertEquals("BUSY", bad("visionSetTrain", """{"set":$s}"""))
        // 模块拿到的：每张图缩小后的字节，框换成缩小后的像素；留着检查的 41 到 50 不在里面
        val b = ByteBuffer.wrap(given).order(ByteOrder.LITTLE_ENDIAN); assertEquals(app.fds.plugin.wire.ModelWire.PACK, b.int); assertEquals(40, b.int); for (i in 0 until 40) { assertEquals(3, b.int); assertEquals(i.toByte(), b.get()); b.short; val boxes = b.int; assertEquals(if (i % 7 == 6) 0 else 1, boxes); if (boxes == 1) assertEquals(listOf(1f, 10f, 7.5f, 10f, 10f), List(5) { b.float }.map { Math.round(it * 100) / 100f }) }; assertFalse(b.hasRemaining())
        assertEquals("""{"width":640,"height":320,"classes":2,"steps":600,"seed":1}""", asked)
        val d = act("visionSetWatch", "{}"); assertEquals("true", d.getValue("done").toString()); assertTrue(d.toString(), d.getValue("path").jsonPrimitive.content.endsWith("/a/model-1.onnx")); assertEquals(5L, File(home, "a/model-1.onnx").length())
        // 检查的 10 张里 9 张有目标（第 42、49 号是空的 → 8 个），每张都多认一个
        val empty = (40 until 50).count { it % 7 == 6 }; assertEquals(10 - empty, d.i("all")); assertEquals(10 - empty, d.i("hit")); assertEquals(10 + empty, d.i("extra")); assertEquals(480, d.i("seconds")); assertNull(d["early"]); assertEquals(false, holds.last()); assertTrue(true in holds)
        // 再练一次：存成新的，不盖掉旧的
        looks = ArrayDeque(listOf(at("done", 600))); act("visionSetTrain", """{"set":$s}"""); assertTrue(act("visionSetWatch", "{}").getValue("path").jsonPrimitive.content.endsWith("model-2.onnx")); home.deleteRecursively()
    }

    @Test fun progressStopsAndProblems() {
        val s = set("b", 20); looks = ArrayDeque(listOf(at("run", 300))); act("visionSetTrain", """{"set":$s,"options":{"steps":600}}"""); val p = act("visionSetWatch", "{}"); assertEquals(50, p.i("percent")); assertEquals(60, p.i("left")); assertEquals("false", p.getValue("done").toString()); assertTrue("$said", said.any { "50%" in it && "60 秒" in it }); val before = said.size; act("visionSetWatch", "{}"); assertEquals("同一个进度只说一次", before, said.size)
        // 快没电：收尾，用练到的；只催一次
        power = 9; act("visionSetWatch", "{}"); act("visionSetWatch", "{}"); assertEquals(1, finished); looks = ArrayDeque(listOf(at("done", 320))); assertEquals("电量低于 10%", act("visionSetWatch", "{}").getValue("early").jsonPrimitive.content); assertEquals("LIMIT", bad("visionSetTrain", """{"set":$s}""")); power = 100
        looks = ArrayDeque(listOf(at("fail", 3, why = "内存不够"))); act("visionSetTrain", """{"set":$s}"""); assertTrue((runCatching { act("visionSetWatch", "{}") }.exceptionOrNull() as VisionError).message!!.contains("内存不够")); assertEquals(false, holds.last()); assertEquals("CLOSED", bad("visionSetWatch", "{}"))
        looks = ArrayDeque(listOf(at("run", 3))); act("visionSetTrain", """{"set":$s}"""); stop = true; assertEquals("CANCELLED", bad("visionSetWatch", "{}")); stop = false; assertEquals(false, holds.last())
        assertEquals("ARG", bad("visionSetTrain", """{"set":${set("c", 5)}}""")); v.close(); val bare = VisionSet.open(File(home, "d"), listOf("甲")); repeat(12) { bare.add(Frame(9, 9, IntArray(81)), JsonArray(emptyList())) { byteArrayOf(1) } }; assertEquals("ARG", bad("visionSetTrain", """{"set":${act("visionSetOpen", """{"path":"d","classes":["甲"]}""").i("id")}}""")); home.deleteRecursively()
    }
}
