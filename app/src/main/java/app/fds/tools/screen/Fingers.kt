package app.fds.tools.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.HandlerThread
import app.fds.BridgeForeground
import app.fds.CageRuntime
import app.fds.core.tool.ToolException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.hypot
import kotlin.math.roundToInt

/** 把一次移动拆成一段一段。只算数，不碰手机。坐标全用整数：系统要求下一段的起点和上一段的终点完全一样。 */
internal object Strokes {
    /** 一段最多这么长：点了停止、换了应用，最多等这么久就能松开。 */
    const val PIECE = 200
    const val MIN = 8
    data class P(val x: Int, val y: Int)
    /** 边走边改的路线：第一个位置是收下那一刻手指在哪，之后每个位置各有自己的时刻（毫秒）。 */
    class Route(private val stops: List<P>, private val at: IntArray) {
        val ms get() = at.last(); val end get() = stops.last()
        fun spot(t: Double): P { if (t >= ms) return end; var i = 1; while (at[i] <= t) i++
            val a = stops[i - 1]; val b = stops[i]; val k = (t - at[i - 1]) / (at[i] - at[i - 1]); return P((a.x + (b.x - a.x) * k).roundToInt(), (a.y + (b.y - a.y) * k).roundToInt()) }
        /** 从手指现在的位置出发，到 to 这一刻为止要经过哪些位置。from：上一次走到了路线上的哪一刻。 */
        fun leg(here: P, from: Double, to: Double): List<P> = (listOf(here) + stops.indices.filter { it > 0 && at[it] > from && at[it] < to }.map { stops[it] } + spot(to)).fold(ArrayList()) { l, p -> if (l.lastOrNull() != p) l.add(p); l }
    }
    /** 沿着折线走了 k（0 到 1）时在哪。 */
    fun along(path: List<P>, k: Double): P {
        val far = path.zipWithNext { a, b -> hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()) }; var left = far.sum() * k.coerceIn(0.0, 1.0)
        for ((i, d) in far.withIndex()) { if (left <= d && d > 0) { val a = path[i]; val b = path[i + 1]; return P((a.x + (b.x - a.x) * left / d).roundToInt(), (a.y + (b.y - a.y) * left / d).roundToInt()) }; left -= d }
        return path.last()
    }
    /** paths：每根手指在这一段里依次经过的点，第一个是起点。 */
    class Piece(val ms: Int, val paths: List<List<P>>)

    /** from：每根手指现在在哪。frames：依次要到的位置，每一项里每根手指一个点。时间按走得最远的那根手指分配。 */
    fun plan(from: List<P>, frames: List<List<P>>, ms: Int): List<Piece> {
        val stops = listOf(from) + frames
        val far = stops.zipWithNext { a, b -> a.indices.maxOf { hypot((b[it].x - a[it].x).toDouble(), (b[it].y - a[it].y).toDouble()) } }
        val total = far.sum(); val at = DoubleArray(stops.size)
        for (i in far.indices) at[i + 1] = at[i] + if (total > 0) far[i] / total * ms else ms.toDouble() / far.size
        at[at.size - 1] = ms.toDouble()
        fun spot(finger: Int, t: Double): P { var i = 0; while (i < far.size - 1 && t > at[i + 1]) i++
            val a = stops[i][finger]; val b = stops[i + 1][finger]; val k = if (at[i + 1] > at[i]) ((t - at[i]) / (at[i + 1] - at[i])).coerceIn(0.0, 1.0) else 1.0
            return P((a.x + (b.x - a.x) * k).roundToInt(), (a.y + (b.y - a.y) * k).roundToInt()) }
        val n = maxOf(1, (ms + PIECE - 1) / PIECE)
        return (0 until n).map { i ->
            val t0 = ms.toDouble() * i / n; val t1 = ms.toDouble() * (i + 1) / n
            Piece((t1.roundToInt() - t0.roundToInt()).coerceAtLeast(1), from.indices.map { f ->
                val mid = (1 until stops.size - 1).filter { at[it] > t0 && at[it] < t1 }.map { stops[it][f] }
                (listOf(if (i == 0) from[f] else spot(f, t0)) + mid + (if (i == n - 1) stops.last()[f] else spot(f, t1))).fold(ArrayList<P>()) { l, p -> if (l.lastOrNull() != p) l.add(p); l }
            })
        }
    }
}

/**
 * 按在屏幕上还没松开的手指，1 到 10 根。同一时间只有一组。
 * 每一段都重新核对权限和遮挡（[check] 和无障碍服务的最终出口），不只在按下时查一次。
 * 松开不需要任何权限：无论出了什么事，都要能松开。
 */
internal class HeldFingers private constructor(private val s: FdsAccessibilityService, private val scope: CageRuntime.Scope?, private val check: (Boolean) -> String?) {
    class Lost(message: String) : Exception(message)
    private val turn = Any()
    @Volatile private var at: List<Strokes.P> = emptyList()
    private var strokes: List<GestureDescription.StrokeDescription> = emptyList()
    /** 已经松开的原因；空 = 还按着。 */
    @Volatile var over: String? = null
        private set
    /** 有人要求松开，正在走的那次移动到下一段就让出来。 */
    @Volatile private var asked: String? = null
    @Volatile private var last = 0L
    private var pass: Any? = null; private var passAt = 0L

    private fun path(l: List<Strokes.P>) = Path().apply { moveTo(l[0].x.toFloat(), l[0].y.toFloat()); for (p in l.drop(1)) lineTo(p.x.toFloat(), p.y.toFloat()) }

    /** 「屏蔽人手触摸」开着时一直放行到松开。它有 10 秒的保险，所以中途换新的凭证。 */
    private fun shield(): Boolean {
        val now = System.nanoTime(); if (pass != null && now - passAt < 4_000_000_000L) return true
        val fresh = Any(); if (!TouchShield.beginPass(s, fresh)) return false
        pass?.let { TouchShield.endPass(s, it) }; pass = fresh; passAt = now; return true
    }

    /** 旁边的线程看过的窗口布局。过期了就当场再看。 */
    @Volatile private var sight: CageRuntime.Sight? = null
    private fun look(): CageRuntime.Sight? = sight?.takeIf { it.fresh } ?: CageRuntime.sight(s).also { sight = it }
    /** 正在走的这一小段，用来算手指此刻在哪。 */
    private class Leg(val path: List<Strokes.P>, val from: Long, val ms: Int)
    @Volatile private var leg: Leg? = null
    private var pieces = 0; private var checking = 0L; private var sending = 0L; private var waiting = 0L; private var between = 0L; private var ended = 0L

    /** 发一段并等它走完。返回空 = 成功。只在拿着 [turn] 时调用。 */
    private fun send(piece: Strokes.Piece): String? {
        if (strokes.isNotEmpty() && piece.paths.all { it.size == 1 }) return rest(piece.ms)
        val next = piece.paths.mapIndexed { i, l -> if (strokes.isEmpty()) GestureDescription.StrokeDescription(path(l), 0, piece.ms.toLong(), true) else strokes[i].continueStroke(path(l), 0, piece.ms.toLong(), true) }
        val done = CountDownLatch(1); var ok = false; val t0 = System.nanoTime(); var t1 = t0; var t2 = t0; var t3 = 0L
        val sent = try { CageRuntime.within(scope) {
            val seen = look(); t1 = System.nanoTime()
            if (seen == null) "前面的应用换了" else if (!shield()) "「屏蔽触摸」没有放行"
            else { leg = Leg(piece.paths[0], t1, piece.ms); if (!s.dispatchHeld(build(next), object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { t3 = System.nanoTime(); ok = true; done.countDown() }
                override fun onCancelled(g: GestureDescription?) { done.countDown() }
            }, hand, seen)) "现在不能操作屏幕" else null.also { t2 = System.nanoTime() } }
        } } catch (e: ToolException) { e.message ?: "这里不能按" }
        if (sent != null) { leg = null; return sent }
        done.await(piece.ms + 1_500L, TimeUnit.MILLISECONDS)
        if (!ok) { leg = null; strokes = emptyList(); return CANCELLED }
        strokes = next; at = piece.paths.map { it.last() }; leg = null; last = System.nanoTime()
        pieces++; checking += t1 - t0; sending += t2 - t1; waiting += t3 - t2 - piece.ms * 1_000_000L; if (ended > 0 && t0 - ended < 100_000_000L) between += t0 - ended; ended = System.nanoTime(); return null
    }
    /** 原地不动：手指本来就按着，不用再发。系统会把没有动静的一段算成失败。检查一样要做。 */
    private fun rest(ms: Int): String? {
        val end = System.nanoTime() + ms * 1_000_000L
        try { CageRuntime.within(scope) { if (!shield()) "「屏蔽触摸」没有放行" else blocked() } } catch (_: Exception) { "看不清前面是什么应用" }?.let { return it }
        while (asked == null) { val left = (end - System.nanoTime()) / 1_000_000; if (left <= 0) break; try { Thread.sleep(minOf(left, 20)) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return "已停止" } }
        last = System.nanoTime(); return asked
    }
    private fun blocked(): String? { if (app.fds.core.kernel.SelfGuard.active()) return "FDS 的弹窗或权限页打开了"; return (look() ?: return "前面的应用换了").covered(at.map { it.x to it.y }) }
    private fun build(l: List<GestureDescription.StrokeDescription>) = GestureDescription.Builder().apply { l.forEach(::addStroke) }.build()

    /** 走到这些位置。没走成就抛出原因，手指这时已经松开。 */
    fun go(frames: List<List<Strokes.P>>, ms: Int) { route = null; synchronized(turn) {
        for (p in Strokes.plan(at, frames, ms)) {
            over?.let { throw Lost(it) }
            val why = asked ?: check(false) ?: send(p) ?: continue
            lift(why); throw Lost(over!!)
        }
    } }

    // ---- 自己沿着路线走，不让插件等 ----

    private class Way(val r: Strokes.Route, val from: Long)
    @Volatile private var route: Way? = null
    private var walker: Thread? = null; private val bell = Object()

    /** 收下路线就返回，手指在另一条线程里走。stops 各带自己的时刻。没走完的旧路线作废。返回手指此刻的位置。 */
    fun glide(stops: List<Strokes.P>, times: List<Int>): Strokes.P {
        over?.let { throw Lost(it) }
        synchronized(bell) {
            val now = System.nanoTime(); val here = leg?.let { Strokes.along(it.path, (now - it.from) / 1e6 / it.ms) } ?: at[0]
            route = Way(Strokes.Route(listOf(here) + stops, intArrayOf(0) + times), now); bell.notifyAll()
            if (walker == null) walker = Thread({ walk() }, "fds-fingers-walk").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }
            return here
        }
    }
    /** 每一小段都按时钟取终点：某一段慢了，下一段自己追上，不会越落越远。 */
    private fun walk() {
        var on: Way? = null; var been = 0.0
        while (over == null) {
            val w = route; val r = w?.r; if (r == null) { synchronized(bell) { if (route == null && over == null) bell.wait(200) }; continue }
            synchronized(turn) {
                if (over != null || route !== w) return@synchronized
                if (on !== w) { on = w; been = 0.0 }
                val t = (System.nanoTime() - w.from) / 1e6
                if (t >= r.ms && at[0] == r.end) { last = System.nanoTime(); if (route === w) route = null; return@synchronized }
                val ms = (if (t < r.ms) minOf(STEP.toDouble(), r.ms - t) else MIN_STEP.toDouble()).roundToInt().coerceAtLeast(MIN_STEP); val to = t + ms
                val why = asked ?: try { check(false) } catch (_: Exception) { "看不清前面是什么应用" } ?: send(Strokes.Piece(ms, listOf(r.leg(at[0], been, to)))); been = to
                if (why != null) lift(why)
            }
        }
    }
    /** 平均每一小段花在哪，毫秒。 */
    fun cost(): Map<String, Double> = synchronized(turn) { val n = maxOf(1, pieces) * 1e6; mapOf("pieces" to pieces.toDouble(), "check" to checking / n, "send" to sending / n, "wait" to waiting / n, "gap" to between / n) }
    /** 停在原地。 */
    fun stay(ms: Int) = synchronized(turn) { val end = System.nanoTime() + ms * 1_000_000L
        do { val left = ((end - System.nanoTime()) / 1_000_000).toInt(); if (left >= Strokes.MIN) go(listOf(at), minOf(left, Strokes.PIECE)) } while (left > Strokes.PIECE) }

    /** 松开。已经松开就什么也不做。 */
    fun release(why: String = "已经调用过 up()") { if (over != null) return; if (asked == null) asked = why; synchronized(turn) { lift(asked!!) } }

    private fun lift(why: String) {
        if (over != null) return
        over = "手指已经松开：$why"; route = null; synchronized(bell) { bell.notifyAll() }
        if (strokes.isNotEmpty()) {
            val done = CountDownLatch(1)
            try {
                val up = strokes.mapIndexed { i, x -> x.continueStroke(path(listOf(at[i])), 0, 1, false) }
                if (s.dispatchGesture(build(up), object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(g: GestureDescription?) { done.countDown() }
                        override fun onCancelled(g: GestureDescription?) { done.countDown() }
                    }, hand)) done.await(500, TimeUnit.MILLISECONDS)
            } catch (_: Exception) { }
            strokes = emptyList()
        }
        pass?.let { TouchShield.endPass(s, it) }; pass = null
        if (now === this) now = null
    }

    /** 插件没有动作时也盯着：太久没动、换了应用、弹出别的窗口、不再允许，都松开。 */
    private fun watch() {
        var seen = BridgeForeground.generation(); var checked = System.nanoTime()
        while (over == null) {
            try { Thread.sleep(if (route != null) 15 else 40) } catch (_: InterruptedException) { }
            val t = System.nanoTime()
            if (t - last > IDLE) { if (Thread.holdsLock(turn)) continue; quiet(t, "超过 3 秒没有新的移动"); continue }
            // 正在走路线时看得勤一些，走的那条线程就不用自己停下来看
            val g = BridgeForeground.generation(); if (g == seen && t - checked < if (route != null) 45_000_000L else 300_000_000L) continue
            seen = g; checked = t
            val why = try { check(true) ?: CageRuntime.within(scope) { sight = CageRuntime.sight(s); blocked() } } catch (_: Exception) { "看不清前面是什么应用" }
            if (why != null) release(why)
        }
    }
    /** 长的移动正在走时不算没动静。 */
    private fun quiet(t: Long, why: String) = synchronized(turn) { if (over == null && System.nanoTime() - last > IDLE) { asked = why; lift(why) } }

    companion object {
        const val MAX = 10
        private const val STEP = 24; private const val MIN_STEP = 10
        private const val IDLE = 3_000_000_000L
        const val CANCELLED = "系统取消了这次手势，多半是你碰了屏幕"
        @Volatile var now: HeldFingers? = null
            private set
        /** 手势的回执走单独的线程，界面忙的时候也不耽误。 */
        private val hand: Handler by lazy { Handler(HandlerThread("fds-fingers").apply { start() }.looper) }

        /** 按下。手指真的按下后才返回；没按下就抛出原因。 */
        fun press(s: FdsAccessibilityService, points: List<Strokes.P>, scope: CageRuntime.Scope?, check: (Boolean) -> String?): HeldFingers {
            now?.release("又按下了新的手指")
            val h = HeldFingers(s, scope, check); h.at = points; h.last = System.nanoTime()
            synchronized(h.turn) { h.send(Strokes.Piece(10, points.map { listOf(it) }))?.let { h.lift(it); throw Lost("没有按下去：$it") } }
            now = h; Thread({ h.watch() }, "fds-fingers-watch").apply { isDaemon = true; start() }
            return h
        }
        /** 别的点击、滑动要用屏幕：先松开。 */
        fun letGo(why: String) { now?.release(why) }
    }
}
