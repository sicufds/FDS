package app.fds.plugin

import java.io.BufferedOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/** 在手机上练小模型：定大小和步数、把图和框打成给模块的一个文件、练完用留出来的图打分。训练本身在模型运行模块里。 */
internal object VisionTrain {
    /** 练的地方。只有 [ModelRunner] 真的去做，测试里可以换掉。 */
    interface Gym { fun start(data: File, options: String); fun look(): JsonObject; fun finish(); fun take(): ByteArray }
    class Plan(val width: Int, val height: Int, val steps: Int, val minutes: Int, val quiet: Boolean)
    /** 一张缩小过的图。 */
    class Small(val jpeg: ByteArray, val w: Int, val h: Int)

    fun plan(e: JsonElement?, w: Int, h: Int, train: Int): Plan {
        val o = if (e == null || e is JsonNull) JsonObject(emptyMap()) else e as? JsonObject ?: VisionBatch.arg("train 里写成 { … }")
        fun int(k: String, range: IntRange, none: Int) = if (o[k] == null || o[k] is JsonNull) none else (o[k] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it == Math.rint(it) && it >= range.first && it <= range.last }?.toInt() ?: VisionBatch.arg("$k 要写 ${range.first} 到 ${range.last} 的整数")
        val size = int("size", 256..960, 640); val k = size.toDouble() / max(w, h)
        // 模块要宽是 64 的倍数、高是 32 的倍数，不够的地方补边
        fun up(v: Double, by: Int) = (ceil(v / by - 1e-6).toInt() * by).coerceIn(64, 1024)
        return Plan(up(w * k, 64), up(h * k, 32), int("steps", 20..20_000, (train * 5).coerceIn(600, 2_000)), int("minutes", 1..600, 0), (o["quiet"] as? JsonPrimitive)?.content == "true")
    }

    /** 写成模块认得的样子，见 ModelWire。 */
    fun write(to: File, set: VisionSet, numbers: List<Int>, plan: Plan, shrink: (ByteArray, Int, Int) -> Small, stopped: () -> Boolean) {
        BufferedOutputStream(to.outputStream(), 1 shl 16).use { out ->
            fun ints(vararg v: Int) = out.write(ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply { v.forEach { putInt(it) } }.array())
            ints(app.fds.plugin.wire.ModelWire.PACK, numbers.size)
            for (n in numbers) { if (stopped()) throw VisionError("CANCELLED", "已停止"); val s = shrink(set.raw(n), (plan.width * 1.2).toInt(), (plan.height * 1.2).toInt()); val b = set.boxes(n, s.w, s.h)
                ints(s.jpeg.size); out.write(s.jpeg); ints(b.size); out.write(ByteBuffer.allocate(b.size * 20).order(ByteOrder.LITTLE_ENDIAN).apply { for (x in b) { putFloat(x.kind.toFloat()); putFloat(((x.l + x.r) / 2).toFloat()); putFloat(((x.t + x.b) / 2).toFloat()); putFloat((x.r - x.l).toFloat()); putFloat((x.b - x.t).toFloat()) } }.array()) }
        }
    }

    /** 没拿去练的图上，认对几个、一共几个、多认了几个。 */
    class Score { var hit = 0; var all = 0; var extra = 0
        fun add(found: List<VisionDetect.Item>, truth: List<VisionSet.Seen>) { val left = found.toMutableList(); all += truth.size
            for (t in truth) left.filter { it.kind == t.kind }.map { it to same(it, t) }.filter { it.second >= .5 }.maxByOrNull { it.second }?.let { hit++; left.remove(it.first) }
            extra += left.size }
        private fun same(a: VisionDetect.Item, b: VisionSet.Seen): Double { val w = min(a.r, b.r) - max(a.l, b.l); val h = min(a.b, b.b) - max(a.t, b.t); if (w <= 0 || h <= 0) return 0.0; val both = w * h; return both / ((a.r - a.l) * (a.b - a.t) + (b.r - b.l) * (b.b - b.t) - both) } }

    /** 还要多少秒。前几步不准，先不说。 */
    fun left(step: Int, steps: Int, seconds: Long): Long? = if (step < 10 || seconds < 5) null else seconds * (steps - step) / step
    fun words(s: Long) = if (s < 90) "$s 秒" else "${(s + 30) / 60} 分钟"

    fun options(p: Plan, classes: Int) = buildJsonObject { put("width", p.width); put("height", p.height); put("classes", classes); put("steps", p.steps); put("seed", 1) }.toString()
}
