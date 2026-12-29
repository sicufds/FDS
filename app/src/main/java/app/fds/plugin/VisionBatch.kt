package app.fds.plugin

import kotlin.math.sqrt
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

/** 批量看图的出错：前面是固定的代码，脚本可以按 e.code 判断。 */
internal class VisionError(val code: String, text: String) : IllegalArgumentException("VISION/$code $text")

/**
 * 在同一帧上一次算很多小块，只把数字送回插件（用法见插件说明书「一次算很多小块」）。
 * 这里只有计算和参数检查：不碰权限、不碰脚本，也不知道是哪个应用。
 */
internal object VisionBatch {
    const val JOBS = 64; const val SAMPLES = 262_144; const val TEMPLATES = 16; const val ELEMENTS = 16_384; const val SIDE = 512
    const val FINDS = 4; const val HITS = 128; const val PER_NCC = 4; const val WORK = 16_000_000L
    private val KEY = Regex("[A-Za-z0-9_-]{1,32}"); private val COLOR = Regex("#?([0-9a-fA-F]{6}|[0-9a-fA-F]{3})")

    /** 一张小模板，已经减过平均值。norm：减过以后的长度，0 表示整张一个颜色，和什么都比不出来。 */
    class Template(val w: Int, val h: Int, val data: DoubleArray, val norm: Double)
    sealed class Job(val key: String, val op: String, val area: Frame.Area, val w: Int = 0, val h: Int = 0)
    class Find(key: String, area: Frame.Area, val rgb: Int, val near: Int, val min: Int, val limit: Int) : Job(key, "find", area)
    class Ratio(key: String, area: Frame.Area, w: Int, h: Int, val low: IntArray, val high: IntArray) : Job(key, "ratio", area, w, h)
    class Columns(key: String, area: Frame.Area, w: Int, h: Int, val threshold: Int) : Job(key, "columns", area, w, h)
    class Ncc(key: String, area: Frame.Area, w: Int, h: Int, val templates: List<Pair<String, Template>>) : Job(key, "ncc", area, w, h)

    fun arg(text: String): Nothing = throw VisionError("ARG", text)
    private fun limit(text: String): Nothing = throw VisionError("LIMIT", text)

    // ---- 参数：全部看完、都对了才开始算 ----

    private fun num(e: JsonElement?): Double? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull && !it.isString }?.doubleOrNull?.takeIf { it.isFinite() }
    private fun whole(e: JsonElement?): Int? = num(e)?.takeIf { it == Math.rint(it) && it in -1e9..1e9 }?.toInt()
    private fun JsonObject.int(who: String, k: String, range: IntRange, default: Int? = null): Int {
        if (this[k] == null || this[k] is JsonNull) return default ?: arg("$who 少了 $k")
        return whole(this[k])?.takeIf { it in range } ?: arg("$who 的 $k 要写 ${range.first} 到 ${range.last} 的整数") }

    fun templates(e: JsonElement?): Map<String, Template> {
        if (e == null || e is JsonNull) return emptyMap()
        val l = e as? JsonArray ?: arg("templates 要写成清单"); if (l.size > TEMPLATES) limit("模板最多 $TEMPLATES 个")
        val out = LinkedHashMap<String, Template>(); var all = 0L
        for (x in l) {
            val o = x as? JsonObject ?: arg("每个模板写成 {key, width, height, data}"); val key = key(o["key"]); if (key in out) arg("模板「$key」写了两次")
            val w = o.int("模板「$key」", "width", 1..SIDE); val h = o.int("模板「$key」", "height", 1..SIDE); all += w.toLong() * h; if (all > ELEMENTS) limit("模板加起来最多 $ELEMENTS 个数")
            val d = o["data"] as? JsonArray ?: arg("模板「$key」少了 data"); if (d.size != w * h) arg("模板「$key」应该有 ${w * h} 个数，给了 ${d.size} 个")
            val v = DoubleArray(d.size) { num(d[it])?.takeIf { n -> n in -1e6..1e6 } ?: arg("模板「$key」里第 ${it + 1} 个不是能用的数") }
            val mean = v.average(); for (i in v.indices) v[i] -= mean
            out[key] = Template(w, h, v, sqrt(v.sumOf { it * it }))
        }
        return out
    }

    private fun key(e: JsonElement?): String = (e as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { KEY.matches(it) } ?: arg("key 要写 1 到 32 个字母、数字、_ 或 -")

    fun jobs(e: JsonElement?, bounds: Frame.Area, templates: Map<String, Template>): List<Job> {
        val l = e as? JsonArray ?: arg("请以清单形式写明计算内容"); if (l.isEmpty()) arg("清单是空的"); if (l.size > JOBS) limit("一批最多 $JOBS 项")
        val out = ArrayList<Job>(l.size); val seen = HashSet<String>(); var samples = 0L; var work = 0L; var finds = 0
        for (x in l) {
            val o = x as? JsonObject ?: arg("每一项写成 {key, op, …}"); val key = key(o["key"]); if (!seen.add(key)) arg("key「$key」写了两次"); val who = "「$key」"
            val op = (o["op"] as? JsonPrimitive)?.contentOrNull
            val area = if (op == "find" && (o["area"] == null || o["area"] is JsonNull)) bounds else {
                val a = (o["area"] as? JsonArray)?.map { whole(it) }; if (a == null || a.size != 4 || a.any { it == null }) arg("$who 的 area 写成 [左, 上, 右, 下] 四个整数")
                val (p, q, r, s) = a.map { it!! }
                if (r <= p || s <= q) arg("$who 的 area 是空的"); if (p < bounds.left || q < bounds.top || r > bounds.right || s > bounds.bottom) arg("$who 的 area 超出了画面 [${bounds.left}, ${bounds.top}, ${bounds.right}, ${bounds.bottom}]")
                Frame.Area(p, q, r, s) }
            if (op == "find") { if (++finds > FINDS) limit("一批里 find 最多 $FINDS 项")
                val c = (o["color"] as? JsonPrimitive)?.contentOrNull?.takeIf { COLOR.matches(it) }?.removePrefix("#") ?: arg("$who 的 color 写成 \"#ff3b30\" 这样")
                out.add(Find(key, area, (if (c.length == 3) c.map { "$it$it" }.joinToString("") else c).toInt(16), o.int(who, "near", 0..255, 24), o.int(who, "min", 1..Int.MAX_VALUE / 4, 16), o.int(who, "limit", 1..HITS, 64))); continue }
            if (op != "ratio" && op != "columns" && op != "ncc") arg("$who 的 op 要写 find、ratio、columns 或 ncc")
            val w = o.int(who, "width", 1..SIDE); val h = o.int(who, "height", 1..SIDE); samples += w.toLong() * h; if (samples > SAMPLES) limit("一批最多取 $SAMPLES 个点")
            fun rgb(k: String): IntArray { val v = (o[k] as? JsonArray)?.map { whole(it)?.takeIf { n -> n in 0..255 } }; if (v == null || v.size != 3 || v.any { it == null }) arg("$who 的 $k 写成 [红, 绿, 蓝]，每个 0 到 255"); return IntArray(3) { v[it]!! } }
            out.add(when (op) {
                "ratio" -> Ratio(key, area, w, h, rgb("low"), rgb("high"))
                "columns" -> Columns(key, area, w, h, o.int(who, "threshold", 0..255))
                else -> { val names = (o["templates"] as? JsonArray)?.map { key(it) } ?: arg("$who 的 templates 写成模板名字的清单"); if (names.isEmpty()) arg("$who 未写明使用的模板"); if (names.size > PER_NCC) limit("$who 最多用 $PER_NCC 个模板")
                    Ncc(key, area, w, h, names.map { n -> val t = templates[n] ?: arg("$who 使用的模板「$n」未登记"); if (t.w > w || t.h > h) arg("模板「$n」比 $who 的网格大")
                        work += (w - t.w + 1L) * (h - t.h + 1L) * t.w * t.h; if (work > WORK) limit("比对的次数过多，把网格或模板改小"); n to t }) }
            })
        }
        return out
    }

    // ---- 计算 ----

    fun run(f: Frame, jobs: List<Job>, stopped: () -> Unit): JsonArray = buildJsonArray { for (j in jobs) { stopped(); add(one(f, j, stopped)) } }

    private fun one(f: Frame, j: Job, stopped: () -> Unit): JsonObject = buildJsonObject {
        put("key", j.key); put("op", j.op)
        if (j is Find) return@buildJsonObject run { put("hits", buildJsonArray { for (h in f.find(j.rgb, j.near, j.area, j.min, j.limit)) add(buildJsonObject { put("x", h.x); put("y", h.y); put("left", h.left); put("top", h.top); put("right", h.right); put("bottom", h.bottom); put("size", h.size) }) }) }
        val px = try { f.scaled(j.area, j.w, j.h) } catch (e: VisionError) { throw e } catch (_: IllegalArgumentException) { arg("「${j.key}」的 area 过小，在当前 scale 下没有采样点") }
        when (j) {
            is Ratio -> { var n = 0; for (p in px) if ((p and 255) in j.low[0]..j.high[0] && (p shr 8 and 255) in j.low[1]..j.high[1] && (p shr 16 and 255) in j.low[2]..j.high[2]) n++
                put("count", n); put("total", px.size); put("ratio", n.toDouble() / px.size) }
            is Columns -> { val c = IntArray(j.w); for (i in px.indices) if (dim(px[i]) > j.threshold) c[i % j.w]++
                put("counts", JsonArray(c.map { JsonPrimitive(it) })); put("total", c.sum()) }
            is Ncc -> { val g = IntArray(px.size) { dim(px[it]) }
                put("matches", buildJsonArray { for ((name, t) in j.templates) { stopped(); val m = best(g, j.w, j.h, t, stopped)
                    add(buildJsonObject { put("key", name); if (m == null) { put("score", JsonNull); put("box", JsonNull) } else { put("score", Math.round(m.score * 1e6) / 1e6)
                        val sx = (j.area.right - j.area.left).toDouble() / j.w; val sy = (j.area.bottom - j.area.top).toDouble() / j.h
                        put("box", buildJsonArray { for (v in listOf(j.area.left + m.x * sx, j.area.top + m.y * sy, j.area.left + (m.x + t.w) * sx, j.area.top + (m.y + t.h) * sy)) add(JsonPrimitive(Math.round(v * 1000) / 1000.0)) }) } }) } }) }
            is Find -> {}
        }
    }
    private fun dim(p: Int) = minOf(p and 255, p shr 8 and 255, p shr 16 and 255)

    class Match(val score: Double, val x: Int, val y: Int)
    /** 在 g（w×h）里找和模板最像的一处：两边各减平均值再比，和亮暗、反差大小无关。同分取上面的，再取左边的。整块一个颜色的地方跳过。 */
    fun best(g: IntArray, w: Int, h: Int, t: Template, stopped: () -> Unit = {}): Match? {
        if (t.norm <= 0) return null
        var top: Match? = null; val n = (t.w * t.h).toLong()
        for (y in 0..h - t.h) { stopped()
            for (x in 0..w - t.w) {
                // 模板的平均值已经是 0，窗口的平均值不用减：乘出来是一样的
                var dot = 0.0; var sum = 0L; var square = 0L; var i = 0
                for (b in 0 until t.h) { val row = (y + b) * w + x; for (a in 0 until t.w) { val v = g[row + a]; dot += v * t.data[i++]; sum += v; square += v * v } }
                val spread = (square * n - sum * sum).toDouble() / n; val size = sqrt(spread) * t.norm; if (size <= 1e-12) continue
                val s = (dot / size).coerceIn(-1.0, 1.0); if (top == null || s > top.score) top = Match(s, x, y)
            } }
        return top
    }
}
