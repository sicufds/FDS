package app.fds.plugin

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/**
 * 目标检测模型的前后两步：把画面等比缩放、补边送进去，把一长串数字解成屏幕上的框（用法见插件说明书「直接得到框」）。
 * 只有计算和参数检查，不认识具体是哪个模型：数字怎么排，由 options 说明，没写的按形状推。
 */
internal object VisionDetect {
    const val SIDE = 1536; const val CLASSES = 256; const val LIMIT = 128; const val ROWS = 100_000; const val BYTES = 32L * 1024 * 1024; private const val KEEP = 1024

    class Options(val area: Frame.Area, val input: Spec, val output: String, val width: Int, val height: Int, val head: String, val layout: String?, val classes: Int?,
        val bgr: Boolean, val from: Float, val to: Float, val pad: Int, val normalized: Boolean, val threshold: Double, val iou: Double, val limit: Int)

    private fun format(text: String): Nothing = throw VisionError("FORMAT", text)
    private fun num(e: JsonElement?): Double? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull && !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }

    fun options(e: JsonElement?, bounds: Frame.Area, inputs: List<Spec>, outputs: List<Spec>): Options {
        val o = if (e == null || e is JsonNull) JsonObject(emptyMap()) else e as? JsonObject ?: VisionBatch.arg("detect 的第二个写成 { … }")
        fun has(k: String) = o[k] != null && o[k] !is JsonNull
        fun int(k: String, range: IntRange, none: Int) = if (!has(k)) none else num(o[k])?.takeIf { it == Math.rint(it) && it >= range.first && it <= range.last }?.toInt() ?: VisionBatch.arg("$k 要写 ${range.first} 到 ${range.last} 的整数")
        fun part(k: String, none: Double) = if (!has(k)) none else num(o[k])?.takeIf { it in 0.0..1.0 } ?: VisionBatch.arg("$k 要写 0 到 1")
        fun word(k: String, all: List<String>): String? = if (!has(k)) null else (o[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it in all } ?: VisionBatch.arg("$k 要写 ${all.joinToString("、") { "\"$it\"" }}")
        val area = if (!has("area")) bounds else { val a = (o["area"] as? JsonArray)?.map { num(it)?.takeIf { v -> v in -1e6..1e6 }?.let(Math::round)?.toInt() }; if (a == null || a.size != 4 || a.any { it == null }) VisionBatch.arg("area 写成 [左, 上, 右, 下] 四个数")
            val (l, t, r, b) = a.map { it!! }; if (r <= l || b <= t) VisionBatch.arg("area 是空的"); if (l < bounds.left || t < bounds.top || r > bounds.right || b > bounds.bottom) VisionBatch.arg("area 超出了画面 [${bounds.left}, ${bounds.top}, ${bounds.right}, ${bounds.bottom}]"); Frame.Area(l, t, r, b) }
        val x = inputs.singleOrNull() ?: format("detect 只支持一个输入的模型，这个有 ${inputs.size} 个。请用 m.run"); val d = x.shape
        if (x.type != "float32" && x.type != "float16" || d.size != 4 || d[0] > 1 || d[1] != 3L) format("模型要的输入是 ${x.type} ${d.toList()}，detect 只支持 [1, 3, 高, 宽] 的小数。请用 m.run")
        fun side(fixed: Long, k: String): Int { val want = int(k, 1..SIDE, 0); if (fixed < 1) return if (want > 0) want else 640; if (fixed > SIDE) format("模型的输入太大：${d.toList()}"); if (want > 0 && want.toLong() != fixed) VisionBatch.arg("$k 写了 $want，但模型固定是 $fixed。不用写"); return fixed.toInt() }
        val names = outputs.map { it.name }; val out = if (has("output")) (o["output"] as? JsonPrimitive)?.contentOrNull?.takeIf { it in names } ?: VisionBatch.arg("模型没有这个 output。它有：" + names.joinToString("、")) else names.singleOrNull() ?: VisionBatch.arg("模型有几个输出，用 output 写明要哪个：" + names.joinToString("、"))
        val r = (o["range"] as? JsonArray)?.map { num(it) }; if (has("range") && (r == null || r.size != 2 || r.any { it == null || it !in -1e4..1e4 })) VisionBatch.arg("range 写成 [0, 1] 这样两个数")
        return Options(area, x, out, side(d[3], "width"), side(d[2], "height"), word("head", listOf("class", "objectness", "xyxy")) ?: "class", word("layout", listOf("BCN", "BNC")), if (has("classes")) int("classes", 1..CLASSES, 1) else null,
            word("order", listOf("rgb", "bgr")) == "bgr", r?.get(0)?.toFloat() ?: 0f, r?.get(1)?.toFloat() ?: 1f, int("pad", 0..255, 114), word("units", listOf("pixel", "normalized")) == "normalized", part("threshold", .35), part("iou", .5), int("limit", 1..LIMIT, 64))
    }

    /** 屏幕上的一块，等比放进模型的输入里：缩成多大、四边补多少，以及怎么换算回来。 */
    class Fit(val area: Frame.Area, val w: Int, val h: Int) {
        private val aw = area.right - area.left; private val ah = area.bottom - area.top; private val s = min(w.toDouble() / aw, h.toDouble() / ah)
        val rw = floor(aw * s + .5).toInt().coerceIn(1, w); val rh = floor(ah * s + .5).toInt().coerceIn(1, h); val px = (w - rw) / 2; val py = (h - rh) / 2
        fun x(v: Double) = area.left + (v - px) * aw / rw
        fun y(v: Double) = area.top + (v - py) * ah / rh
    }

    fun prepare(f: Frame, o: Options, g: Fit): TensorIn {
        val c = try { f.scaled(g.area, g.rw, g.rh) } catch (_: IllegalArgumentException) { VisionBatch.arg("area 太小，这个 scale 下一个点都不到") }
        val table = FloatArray(256) { o.from + it / 255f * (o.to - o.from) }; val half = o.input.type == "float16"; val n = o.width * o.height
        return TensorIn(o.input.name, o.input.type, longArrayOf(1, 3, o.height.toLong(), o.width.toLong()), n * 3 * if (half) 2 else 4) { b ->
            // 一层一层写：先整层填成补边的颜色，再盖上画面
            val layer = FloatArray(n); val floats = if (half) null else b.asFloatBuffer(); val halves = if (half) b.asShortBuffer() else null
            for (i in 0..2) { val move = (if (o.bgr) 2 - i else i) * 8; java.util.Arrays.fill(layer, table[o.pad])
                for (y in 0 until g.rh) { val from = y * g.rw; val to = (y + g.py) * o.width + g.px; for (x in 0 until g.rw) layer[to + x] = table[c[from + x] shr move and 255] }
                if (floats != null) floats.put(layer) else for (v in layer) halves!!.put(Tensors.half(v)) }
        }
    }

    class Item(val row: Int, val kind: Int, val score: Double, val l: Double, val t: Double, val r: Double, val b: Double)
    class Found(val items: List<Item>, val truncated: Boolean)

    fun decode(out: ModelRunner.Out, o: Options, g: Fit, stopped: () -> Unit = {}): Found {
        val shape = out.shape.toList(); if (out.type != "float32" || shape.size != 3 || shape[0] != 1L) format("输出「${out.name}」是 ${out.type} $shape，不是 [1, 数量, 每个几项] 这样的检测结果。带分割、姿态的模型请用 m.run")
        val extra = if (o.head == "objectness") 5 else 4; val want = if (o.head == "xyxy") 6 else o.classes?.plus(extra)?.toLong()?.toInt()
        val flat = when { o.layout != null -> o.layout == "BNC"; want != null && shape[1] == want.toLong() && shape[2] != want.toLong() -> false; want != null -> true; else -> shape[2] < shape[1] }
        val k = (if (flat) shape[2] else shape[1]).toInt(); val n = (if (flat) shape[1] else shape[2]).toInt(); val classes = if (o.head == "xyxy") o.classes ?: CLASSES else k - extra
        if (want != null && k != want || classes !in 1..CLASSES) format("输出「${out.name}」的形状是 $shape，和写的 head、classes 对不上" + if (want != null) "，应该有一边是 $want" else "")
        if (n > ROWS || k.toLong() * n * 4 > BYTES) throw VisionError("LIMIT", "输出太大：$shape"); if (out.data.size.toLong() != k.toLong() * n * 4) format("输出的长度和形状 $shape 对不上")
        val v = FloatArray(k * n).also { ByteBuffer.wrap(out.data).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(it) }; stopped()
        val best = FloatArray(n) { Float.NEGATIVE_INFINITY }; val kind = IntArray(n); fun at(f: Int, i: Int) = if (flat) v[i * k + f] else v[f * n + i]
        if (o.head == "xyxy") for (i in 0 until n) { best[i] = at(4, i); val c = at(5, i); kind[i] = if (c >= 0 && c < classes && c == Math.rint(c.toDouble()).toFloat()) c.toInt() else -1 }
        else { for (c in 0 until classes) for (i in 0 until n) { val s = at(extra + c, i); if (s > best[i]) { best[i] = s; kind[i] = c } }
            if (extra == 5) for (i in 0 until n) best[i] *= at(4, i) }
        val all = ArrayList<Item>(); val least = o.threshold.toFloat(); val kx = if (o.normalized) o.width.toDouble() else 1.0; val ky = if (o.normalized) o.height.toDouble() else 1.0
        for (i in 0 until n) {
            val s = best[i]; if (s > 1.01f && s.isFinite()) format("分数超过了 1（$s）。多半是导出时少了最后一步，或者 head、layout 写错了")
            if (!(s >= least) || s > 1.01f || kind[i] < 0) continue
            var l = at(0, i) * kx; var t = at(1, i) * ky; var r = at(2, i) * kx; var b = at(3, i) * ky
            if (o.head != "xyxy") { val w = r; val h = b; r = l + w / 2; b = t + h / 2; l -= w / 2; t -= h / 2 }
            if (!(l + t + r + b).isFinite()) continue
            val a = g.area; val x0 = g.x(l).coerceIn(a.left.toDouble(), a.right.toDouble()); val y0 = g.y(t).coerceIn(a.top.toDouble(), a.bottom.toDouble()); val x1 = g.x(r).coerceIn(a.left.toDouble(), a.right.toDouble()); val y1 = g.y(b).coerceIn(a.top.toDouble(), a.bottom.toDouble())
            if (x1 > x0 && y1 > y0) all.add(Item(i, kind[i], min(1.0, s.toDouble()), x0, y0, x1, y1))
        }
        all.sortWith(compareByDescending<Item> { it.score }.thenBy { it.row }); var cut = false; stopped()
        val some = if (o.head == "xyxy") all else { cut = all.size > KEEP; val keep = ArrayList<Item>(); for (i in if (cut) all.subList(0, KEEP) else all) if (keep.none { it.kind == i.kind && iou(it, i) > o.iou }) keep.add(i); keep }
        return if (some.size > o.limit) Found(some.subList(0, o.limit), true) else Found(some, cut)
    }

    private fun iou(a: Item, b: Item): Double { val w = min(a.r, b.r) - max(a.l, b.l); val h = min(a.b, b.b) - max(a.t, b.t); if (w <= 0 || h <= 0) return 0.0
        val both = w * h; return both / ((a.r - a.l) * (a.b - a.t) + (b.r - b.l) * (b.b - b.t) - both) }

    fun json(f: Found) = buildJsonArray { for (i in f.items) add(buildJsonObject {
        put("x", Math.round((i.l + i.r) / 2)); put("y", Math.round((i.t + i.b) / 2)); put("box", buildJsonArray { for (v in listOf(i.l, i.t, i.r, i.b)) add(JsonPrimitive(Math.round(v * 10) / 10.0)) }); put("classId", i.kind); put("score", Math.round(i.score * 1e4) / 1e4) }) }
}
