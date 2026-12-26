package app.fds.plugin

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/**
 * 把每一帧找到的框连起来：同一个东西一直用同一个编号，顺便算出它往哪走、多快。
 * 只按位置和类别对，不看画面。一个实例只在一条线程上用。
 */
internal class VisionTracks(e: JsonElement?) {
    class Seen(val l: Double, val t: Double, val r: Double, val b: Double, val kind: Int, val score: Double)
    private class Track(val id: Int, val kind: Int, var l: Double, var t: Double, var r: Double, var b: Double, var score: Double, var seen: Double, var vx: Double = 0.0, var vy: Double = 0.0, var now: Boolean = true) {
        val x get() = (l + r) / 2; val y get() = (t + b) / 2
        fun move(dx: Double, dy: Double) { l += dx; r += dx; t += dy; b += dy } }

    private val near: Double; private val lost: Double
    private val live = ArrayList<Track>(); private var last = Double.NEGATIVE_INFINITY; private var ids = 0
    init { val o = if (e == null || e is JsonNull) JsonObject(emptyMap()) else e as? JsonObject ?: VisionBatch.arg("tracker 里写成 { … }"); near = number(o["matchPx"], "matchPx", 1.0, 512.0, 60.0); lost = number(o["maxLostMs"], "maxLostMs", 0.0, 1000.0, 280.0) }

    /** 编号接着往下数，不会和之前的重复。 */
    fun reset() { live.clear(); last = Double.NEGATIVE_INFINITY }

    /** at：这一帧的时刻，毫秒。 */
    fun update(at: Double, bounds: Frame.Area, seen: List<Seen>, shiftX: Double, shiftY: Double, ahead: Double): JsonArray {
        if (at <= last) throw VisionError("ORDER", "这一帧已经算过，或者比上一帧还早。画面没动时（f.still）跳过它")
        val dt = if (last.isInfinite()) 0.0 else (at - last) / 1000; last = at
        live.removeAll { at - it.seen > lost }
        // 先按速度推到现在的位置，再找离得最近的
        class Pair(val track: Track, val i: Int, val far: Double, val same: Double)
        val pairs = ArrayList<Pair>()
        for (k in live) { val dx = shiftX + k.vx * dt; val dy = shiftY + k.vy * dt; val x = k.x + dx; val y = k.y + dy
            for ((i, s) in seen.withIndex()) if (s.kind == k.kind) { val d = hypot((s.l + s.r) / 2 - x, (s.t + s.b) / 2 - y); if (d <= near) pairs.add(Pair(k, i, d, iou(k, dx, dy, s))) } }
        pairs.sortWith(compareBy<Pair> { it.far }.thenByDescending { it.same }.thenBy { it.track.id }.thenBy { it.i })
        val taken = HashSet<Int>(); for (k in live) k.now = false
        for (p in pairs) { val k = p.track; if (k.now || !taken.add(p.i)) continue; val s = seen[p.i]; k.now = true
            if (dt > 0) { k.vx = .5 * k.vx + .5 * ((s.l + s.r) / 2 - k.x - shiftX) / dt; k.vy = .5 * k.vy + .5 * ((s.t + s.b) / 2 - k.y - shiftY) / dt }
            k.l = s.l; k.t = s.t; k.r = s.r; k.b = s.b; k.score = s.score; k.seen = at }
        for (k in live) if (!k.now) k.move(shiftX + k.vx * dt, shiftY + k.vy * dt)
        live.removeAll { it.r <= bounds.left || it.l >= bounds.right || it.b <= bounds.top || it.t >= bounds.bottom }
        for (i in seen.indices.filter { it !in taken }.sortedByDescending { seen[it].score }) { val s = seen[i]
            // 满了：先让出最久没看到的
            if (live.size >= MAX) { val old = live.filter { !it.now }.minByOrNull { it.seen } ?: break; live.remove(old) }
            live.add(Track(++ids, s.kind, s.l, s.t, s.r, s.b, s.score, at)) }
        return buildJsonArray { for (k in live.sortedBy { it.id }) add(buildJsonObject {
            put("id", k.id); put("classId", k.kind); put("x", Math.round(k.x)); put("y", Math.round(k.y))
            put("box", buildJsonArray { for (v in listOf(max(k.l, bounds.left.toDouble()), max(k.t, bounds.top.toDouble()), min(k.r, bounds.right.toDouble()), min(k.b, bounds.bottom.toDouble()))) add(JsonPrimitive(Math.round(v * 10) / 10.0)) })
            put("score", Math.round(k.score * 1e4) / 1e4); put("state", if (k.now) "observed" else "coasting"); put("lastSeen", Math.round(k.seen * 10) / 10.0); put("missedMs", Math.round((at - k.seen) * 10) / 10.0)
            put("vx", Math.round(k.vx * 10) / 10.0); put("vy", Math.round(k.vy * 10) / 10.0)
            val x = k.x + k.vx * ahead / 1000; val y = k.y + k.vy * ahead / 1000
            put("predictedCenter", if (x < bounds.left || y < bounds.top || x >= bounds.right || y >= bounds.bottom) JsonNull else buildJsonArray { add(JsonPrimitive(Math.round(x * 10) / 10.0)); add(JsonPrimitive(Math.round(y * 10) / 10.0)) })
        }) }
    }

    private fun iou(k: Track, dx: Double, dy: Double, s: Seen): Double { val w = min(k.r + dx, s.r) - max(k.l + dx, s.l); val h = min(k.b + dy, s.b) - max(k.t + dy, s.t); if (w <= 0 || h <= 0) return 0.0
        val both = w * h; return both / ((k.r - k.l) * (k.b - k.t) + (s.r - s.l) * (s.b - s.t) - both) }

    companion object {
        const val MAX = 128
        fun number(e: JsonElement?, k: String, from: Double, to: Double, none: Double): Double = if (e == null || e is JsonNull) none else (e as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.takeIf { it.isFinite() && it in from..to } ?: VisionBatch.arg("$k 要写 ${from.toLong()} 到 ${to.toLong()}")
        fun box(o: JsonObject, who: String): DoubleArray { val a = (o["box"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.doubleOrNull?.takeIf { v -> v.isFinite() && v in -1e6..1e6 } }
            if (a == null || a.size != 4 || a.any { it == null }) VisionBatch.arg("$who 的 box 写成 [左, 上, 右, 下]"); return DoubleArray(4) { a[it]!! }.also { if (it[2] <= it[0] || it[3] <= it[1]) VisionBatch.arg("$who 的 box 不对：右边要比左边大，下边要比上边大") } }
        fun seen(e: JsonElement?): List<Seen> { val l = e as? JsonArray ?: VisionBatch.arg("找到的东西写成清单，没有就写 []"); if (l.size > MAX) throw VisionError("LIMIT", "一帧最多 $MAX 个")
            return l.mapIndexed { i, x -> val who = "第 ${i + 1} 个"; val o = x as? JsonObject ?: VisionBatch.arg("$who 要写成 { box, classId, score }"); val b = box(o, who); val c = number(o["classId"], "$who 的 classId", 0.0, 9999.0, 0.0)
                Seen(b[0], b[1], b[2], b[3], c.toInt().also { if (it.toDouble() != c) VisionBatch.arg("$who 的 classId 要写整数") }, number(o["score"], "$who 的 score", 0.0, 1.0, 1.0)) } }
    }
}
