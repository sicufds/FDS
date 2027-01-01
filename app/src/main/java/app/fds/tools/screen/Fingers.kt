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
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.hypot
import kotlin.math.roundToInt

/** 把一次移动拆成一段一段。只算数，不碰手机。坐标全用整数：系统要求下一段的起点和上一段的终点完全一样。 */
internal object Strokes {
    const val MIN = 8
    data class P(val x: Int, val y: Int)
    /** 边走边改的路线：第一个位置是收下那一刻手指在哪，之后每个位置各有自己的时刻（毫秒）。 */
    class Route(private val stops: List<P>, private val at: IntArray) {
        /** 走到 t 时整体再挪开 (dx, dy)，用 ms 毫秒挪到位；剩下的路照走。 */
        fun shifted(t: Double, dx: Int, dy: Int, over: Int, fit: (P) -> P): Pair<List<P>, List<Int>> {
            val left = (at.filter { it > t }.map { maxOf(1, Math.ceil(it - t).toInt()) } + over).distinct().sorted()
            return left.map { n -> val p = spot(t + n); val k = minOf(1.0, n.toDouble() / over); fit(P((p.x + dx * k).roundToInt(), (p.y + dy * k).roundToInt())) } to left }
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
    /** 折线上从 k0 走到 k1（0 到 1）要经过哪些位置。 */
    fun part(path: List<P>, k0: Double, k1: Double): List<P> {
        val far = path.zipWithNext { a, b -> hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble()) }; val all = far.sum(); val out = arrayListOf(along(path, k0)); var been = 0.0
        for ((i, d) in far.withIndex()) { been += d; if (been > all * k0 && been < all * k1) out.add(path[i + 1]) }
        out.add(if (k1 >= 1.0) path.last() else along(path, k1)); return out.fold(ArrayList()) { l, p -> if (l.lastOrNull() != p) l.add(p); l }
    }
    /** paths：每根手指在这一段里依次经过的点，第一个是起点。 */
    class Piece(val ms: Int, val paths: List<List<P>>)

    /** 每到一处是什么时刻：按走得最远的那根手指分配，匀速走完。 */
    fun times(stops: List<List<P>>, ms: Int): DoubleArray {
        val far = stops.zipWithNext { a, b -> a.indices.maxOf { hypot((b[it].x - a[it].x).toDouble(), (b[it].y - a[it].y).toDouble()) } }
        val total = far.sum(); val at = DoubleArray(stops.size)
        for (i in far.indices) at[i + 1] = at[i] + if (total > 0) far[i] / total * ms else ms.toDouble() / far.size
        at[at.size - 1] = ms.toDouble(); return at
    }
    /** 几根手指一起走的路。from：现在在哪。frames：依次要到的位置，每一项里每根手指一个点。 */
    class Track(from: List<P>, frames: List<List<P>>, val ms: Int) {
        private val stops = listOf(from) + frames; private val at = times(stops, ms)
        private fun spot(f: Int, t: Double): P { if (t >= ms) return stops.last()[f]; var i = 0; while (i < stops.size - 2 && t > at[i + 1]) i++
            val a = stops[i][f]; val b = stops[i + 1][f]; val k = if (at[i + 1] > at[i]) ((t - at[i]) / (at[i + 1] - at[i])).coerceIn(0.0, 1.0) else 1.0
            return P((a.x + (b.x - a.x) * k).roundToInt(), (a.y + (b.y - a.y) * k).roundToInt()) }
        /** 从手指现在的位置出发，到 t1 为止各自要经过哪些位置。 */
        fun leg(here: List<P>, t0: Double, t1: Double): List<List<P>> = here.indices.map { f ->
            (listOf(here[f]) + (1 until stops.size - 1).filter { at[it] > t0 && at[it] < t1 }.map { stops[it][f] } + spot(f, t1)).fold(ArrayList<P>()) { l, p -> if (l.lastOrNull() != p) l.add(p); l } }
    }
}

/**
 * 一次按下的手指，1 到 10 根，还没松开。可以同时有好几组，各走各的、各自松开；加起来最多 10 根。
 * 系统同一时间只认一个手势，所以几组都在时，由轮到的那一组把大家的下一小段合成一个手势发出去，见 [mixed]。
 * 每一段都重新核对权限和遮挡（[check] 和无障碍服务的最终出口），不只在按下时查一次。
 * 松开不需要任何权限：无论出了什么事，都要能松开。
 */
internal class HeldFingers private constructor(private val s: FdsAccessibilityService, private val scope: CageRuntime.Scope?, private val check: (Boolean) -> String?, /** 每根手指占的位置，别的组不会重。 */ val slots: List<Int>) {
    class Lost(message: String) : Exception(message)
    private val turn = Any()
    @Volatile private var at: List<Strokes.P> = emptyList()
    /** 只在拿着 [stage] 时读写。 */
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
        if (down && piece.paths.all { it.size == 1 }) return rest(piece.ms)
        if (joined) return blend(piece)
        dead?.let { return it }
        stage.withLock { if (others().none { it.strokes.isNotEmpty() || it.want != null }) return alone(piece) }
        val w = Want(piece); want = w
        try { while (true) stage.withLock { if (w.over) return w.why; mixed() } } finally { want = null }
    }
    /** 屏幕上只有这一组。只在拿着 [stage] 时调用。 */
    private fun alone(piece: Strokes.Piece): String? {
        val next = piece.paths.mapIndexed { i, l -> if (strokes.isEmpty()) GestureDescription.StrokeDescription(path(l), 0, piece.ms.toLong(), true) else strokes[i].continueStroke(path(l), 0, piece.ms.toLong(), true) }
        val done = CountDownLatch(1); var ok = false; val t0 = System.nanoTime(); var t1 = t0; var t2 = t0; var t3 = 0L
        val sent = try { CageRuntime.within(scope) {
            val seen = look(); t1 = System.nanoTime()
            if (seen == null) "前台应用已切换" else if (!shield()) "「屏蔽触摸」没有放行"
            else { leg = Leg(piece.paths[0], t1, piece.ms); if (!s.dispatchHeld(build(next), object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { t3 = System.nanoTime(); ok = true; done.countDown() }
                override fun onCancelled(g: GestureDescription?) { done.countDown() }
            }, hand, seen)) "现在不能操作屏幕" else null.also { t2 = System.nanoTime() } }
        } } catch (e: ToolException) { e.message ?: "这里不能按" }
        if (sent != null) { leg = null; return sent }
        done.await(piece.ms + 1_500L, TimeUnit.MILLISECONDS)
        if (!ok) { leg = null; strokes = emptyList(); down = false; return (CANCELLED + StuckFingers.hint).also { dead = it } }
        strokes = next; down = true; at = piece.paths.map { it.last() }; leg = null; last = System.nanoTime()
        pieces++; checking += t1 - t0; sending += t2 - t1; waiting += t3 - t2 - piece.ms * 1_000_000L; if (ended > 0 && t0 - ended < 100_000_000L) between += t0 - ended; ended = System.nanoTime(); return null
    }

    // ---- 几组手指同时按着 ----

    /** 要走的一段。k：走了多少，0 到 1。 */
    private class Want(val piece: Strokes.Piece) { var k = 0.0; @Volatile var over = false; var why: String? = null; val left get() = Math.ceil((1 - k) * piece.ms).toInt()
        fun end(w: String?) { why = w; over = true } }
    @Volatile private var want: Want? = null
    /** 手势已经没了，这一组还不知道：下一次动或者盯着的线程看到时松开。 */
    @Volatile private var dead: String? = null
    private fun others() = held.filter { it !== this && !it.joined }
    private fun lose(why: String) { val w = want; if (w != null && !w.over) w.end(why) else dead = why }

    /** 把每一组的下一小段合成一个手势发出去，等它走完。没有要走的也得写进去，不然系统当它松开了。只在拿着 [stage] 时调用。 */
    private fun mixed() {
        // 别的组刚走完一段、马上就有下一段：稍等一下合在一起，不然两组只能轮流走
        val t = System.nanoTime(); while (System.nanoTime() - t < 3_000_000L && others().any { it.route != null && it.want == null && it.strokes.isNotEmpty() }) java.util.concurrent.locks.LockSupport.parkNanos(200_000L)
        val sent = try { CageRuntime.within(scope) {
            val seen = look(); val all = held.filter { !it.joined && (it.strokes.isNotEmpty() || it.want?.over == false) }.toMutableList(); val old = all.any { it.strokes.isNotEmpty() }
            if (seen == null) return@within all to "前台应用已切换"
            // 新的手指落在别的窗口上：只有它按不下去，已经按着的不受影响
            all.removeAll { h -> h.strokes.isEmpty() && seen.covered(h.at.map { it.x to it.y })?.also { h.want?.end(it) } != null }
            if (want?.over != false) return@within null
            if (!shield()) return@within all to "「屏蔽触摸」没有放行"
            val ms = maxOf(MIN_STEP, all.mapNotNull { it.want?.takeIf { w -> !w.over }?.left }.min()); val begin = System.nanoTime()
            class One(val h: HeldFingers, val w: Want?, val k: Double, val paths: List<List<Strokes.P>>)
            val l = all.map { h -> val w = h.want?.takeIf { !it.over }; val k = if (w == null) 0.0 else (w.k + ms.toDouble() / w.piece.ms).let { if ((1 - it) * w.piece.ms < MIN_STEP) 1.0 else it }
                One(h, w, k, h.at.mapIndexed { i, p -> if (w == null) listOf(p) else (listOf(p) + Strokes.part(w.piece.paths[i], w.k, k).drop(1)) }) }
            // 谁都没有真的动：不用发
            if (l.all { o -> o.h.strokes.isNotEmpty() && o.paths.all { it.size == 1 } }) { Thread.sleep(ms.toLong()); val now = System.nanoTime(); for (o in l) if (o.w != null) { o.w.k = o.k; o.h.last = now; if (o.k >= 1) o.w.end(null) }; return@within null }
            // 新按下的晚 1 毫秒：第一刻只能有接着走的手指，系统才认得这是同一个手势
            val next = l.map { o -> o.paths.mapIndexed { i, p -> if (o.h.strokes.isNotEmpty()) o.h.strokes[i].continueStroke(o.h.path(p), 0, ms.toLong(), true) else if (old) GestureDescription.StrokeDescription(path(p), 1, ms - 1L, true) else GestureDescription.StrokeDescription(path(p), 0, ms.toLong(), true) } }
            for (o in l) if (o.w != null) o.h.leg = Leg(o.paths[0], begin, ms)
            val done = CountDownLatch(1); var ok = false
            val went = try { s.dispatchHeld(build(next.flatten()), object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { ok = true; done.countDown() }
                override fun onCancelled(g: GestureDescription?) { done.countDown() }
            }, hand, seen) } catch (e: ToolException) { l.forEach { it.h.leg = null }; return@within all to (e.message ?: "这里不能按") }
            if (!went) { l.forEach { it.h.leg = null }; return@within all to "现在不能操作屏幕" }
            done.await(ms + 1_500L, TimeUnit.MILLISECONDS); val now = System.nanoTime()
            for ((n, o) in l.withIndex()) { o.h.leg = null
                if (!ok) { o.h.strokes = emptyList(); o.h.down = false; continue }
                o.h.strokes = next[n]; o.h.at = o.paths.map { it.last() }; o.h.down = true
                if (o.w != null) { o.w.k = o.k; o.h.last = now; o.h.pieces++; if (o.k >= 1) o.w.end(null) } }
            if (ok) null else all to CANCELLED + StuckFingers.hint
        } } catch (e: ToolException) { listOf(this) to (e.message ?: "这里不能按") }
        sent?.let { (all, why) -> for (h in all) h.lose(why) }
    }
    /** 和用户的手合在一起发：位置直接交给 [app.fds.launcher.TouchLink]，每 8 毫秒一次，随时能停在半路。检查和别的手势一样。 */
    private fun blend(piece: Strokes.Piece): String? {
        val t0 = System.nanoTime(); var t1 = t0
        val stop = try { CageRuntime.within(scope) { val seen = look(); t1 = System.nanoTime()
            if (app.fds.core.kernel.SelfGuard.active()) "FDS 弹窗或权限页已打开" else if (seen == null) "前台应用已切换" else seen.covered(piece.paths.map { it[0].x to it[0].y }) } } catch (_: Exception) { "无法识别前台应用" }
        if (stop != null) return stop
        val ticket = app.fds.update.confirmationGate.beginInput() ?: return "现在不能操作屏幕"
        try {
            leg = Leg(piece.paths[0], t1, piece.ms); val end = t1 + piece.ms * 1_000_000L
            while (true) {
                val now = System.nanoTime(); val k = if (now >= end) 1.0 else (now - t1).toDouble() / (end - t1); val p = piece.paths.map { Strokes.along(it, k) }
                if (!app.fds.launcher.TouchLink.fingers(p.withIndex().associate { slots[it.index] to it.value }, this)) { down = false; return "「一起操作」已停止" }
                at = p; down = true; if (k >= 1.0 || cutting || asked != null) break
                java.util.concurrent.locks.LockSupport.parkNanos(minOf(8_000_000L, end - now))
            }
        } finally { leg = null; app.fds.update.confirmationGate.endInput(ticket) }
        last = System.nanoTime(); pieces++; checking += t1 - t0; if (ended > 0 && t0 - ended < 100_000_000L) between += t0 - ended; ended = last; return null
    }
    /** 原地不动：手指本来就按着，不用再发。系统会把没有动静的一段算成失败。检查一样要做。 */
    private fun rest(ms: Int): String? {
        val end = System.nanoTime() + ms * 1_000_000L
        try { CageRuntime.within(scope) { if (!shield()) "「屏蔽触摸」没有放行" else blocked() } } catch (_: Exception) { "无法识别前台应用" }?.let { return it }
        while (asked == null && !cutting) { val left = (end - System.nanoTime()) / 1_000_000; if (left <= 0) break; try { Thread.sleep(minOf(left, 20)) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return "已停止" } }
        last = System.nanoTime(); return asked
    }
    private fun blocked(): String? { if (app.fds.core.kernel.SelfGuard.active()) return "FDS 弹窗或权限页已打开"; return (look() ?: return "前台应用已切换").covered(at.map { it.x to it.y }) }
    private fun build(l: List<GestureDescription.StrokeDescription>) = GestureDescription.Builder().apply { l.forEach(::addStroke) }.build()

    fun where() = at
    /** 手指真的按着。 */
    @Volatile private var down = false
    /** 按下那一刻已经和用户的手合在一起了；整根手指从头到尾走同一条路。 */
    private var joined = false
    /** 有人要正在走的这一程马上停下，手指不松开。 */
    @Volatile private var cutting = false

    /** 马上停在半路，手指继续按着。返回停在哪。 */
    fun cancel(): List<Strokes.P> { over?.let { throw Lost(it) }
        synchronized(bell) { cutting = true; route = null; bell.notifyAll() }
        return synchronized(turn) { cutting = false; last = System.nanoTime(); over?.let { throw Lost(it) }; at } }

    /** 走到这些位置，走完才返回；被 [cancel] 或新的路线打断时提前返回。没走成就抛出原因，手指这时已经松开。 */
    fun go(frames: List<List<Strokes.P>>, ms: Int) {
        if (at.size == 1) { val stops = frames.map { it[0] }; val job = follow { here -> stops to Strokes.times(listOf(listOf(here)) + frames, ms).drop(1).map { it.roundToInt() } }.second
            synchronized(bell) { while (over == null && route?.job === job) bell.wait(50) }; over?.let { throw Lost(it) }; return }
        route = null; synchronized(turn) {
            over?.let { throw Lost(it) }
            val track = Strokes.Track(at, frames, ms); val t0 = System.nanoTime(); var been = 0.0
            while (true) {
                val t = (System.nanoTime() - t0) / 1e6; if (been >= ms) break
                val step = step(ms - t); val to = t + step
                val why = asked ?: check(false) ?: send(Strokes.Piece(step, track.leg(at, been, to))); been = to
                if (why != null) { lift(why); throw Lost(over!!) }
                if (cutting) break
            }
        }
    }
    /** 这一小段走多久：剩得不多就一次走完。 */
    private fun step(left: Double) = (if (left <= STEP + MIN_STEP) left else STEP.toDouble()).roundToInt().coerceAtLeast(MIN_STEP)

    // ---- 自己沿着路线走，不让插件等 ----

    /** job：同一程。中途微调不算换了一程。 */
    private class Way(val r: Strokes.Route, val from: Long, val job: Any)
    @Volatile private var route: Way? = null
    private var walker: Thread? = null; private val bell = Object()

    /** 换一条路线。make 拿到手指此刻的位置，返回要经过的位置和各自的时刻。 */
    private fun follow(job: Any = Any(), make: (Strokes.P) -> Pair<List<Strokes.P>, List<Int>>): Pair<Strokes.P, Any> {
        over?.let { throw Lost(it) }
        synchronized(bell) {
            val now = System.nanoTime(); val here = leg?.let { Strokes.along(it.path, (now - it.from) / 1e6 / it.ms) } ?: at[0]; val (stops, times) = make(here)
            route = Way(Strokes.Route(listOf(here) + stops, intArrayOf(0) + times), now, job); bell.notifyAll()
            if (walker == null) walker = Thread({ walk() }, "fds-fingers-walk").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }
            return here to job
        }
    }
    /** 收下路线就返回，手指在另一条线程里走。stops 各带自己的时刻。没走完的旧路线作废。返回手指此刻的位置。 */
    fun glide(stops: List<Strokes.P>, times: List<Int>): Strokes.P = follow { stops to times }.first
    /** 在现在的基础上再挪 (dx, dy)，用 ms 毫秒挪到位。正在走的路线整体跟着挪，剩下的照走。收下就返回手指此刻的位置。 */
    fun moveBy(dx: Int, dy: Int, ms: Int, fit: (Strokes.P) -> Strokes.P): Strokes.P = synchronized(bell) {
        val w = route; val t = if (w == null) 0.0 else (System.nanoTime() - w.from) / 1e6
        if (w == null || t >= w.r.ms) { val from = w?.r?.end; follow { here -> val p = from ?: here; listOf(fit(Strokes.P(p.x + dx, p.y + dy))) to listOf(ms) }.first }
        else { val (stops, times) = w.r.shifted(t, dx, dy, ms, fit); follow(w.job) { stops to times }.first }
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
                if (t >= r.ms && at[0] == r.end) { last = System.nanoTime(); synchronized(bell) { if (route === w) route = null; bell.notifyAll() }; return@synchronized }
                val ms = step(r.ms - t); val to = t + ms
                val why = asked ?: try { check(false) } catch (_: Exception) { "无法识别前台应用" } ?: send(Strokes.Piece(ms, listOf(r.leg(at[0], been, to)))); been = to
                if (why != null) lift(why)
            }
        }
    }
    /** 平均每一小段花在哪，毫秒。 */
    fun cost(): Map<String, Double> = synchronized(turn) { val n = maxOf(1, pieces) * 1e6; mapOf("pieces" to pieces.toDouble(), "check" to checking / n, "send" to sending / n, "wait" to waiting / n, "gap" to between / n) }
    /** 停在原地。 */
    fun stay(ms: Int) = go(listOf(at), ms)

    /** 松开。已经松开就什么也不做。 */
    fun release(why: String = "已调用过 up()") { if (over != null) return; if (asked == null) asked = why; synchronized(turn) { lift(asked!!) } }

    private fun lift(why: String) {
        if (over != null) return
        over = "手指已松开：$why"; route = null; synchronized(bell) { bell.notifyAll() }
        if (joined) { app.fds.launcher.TouchLink.fingers(emptyMap(), this); down = false }
        stage.withLock { if (strokes.isNotEmpty()) {
            // 别的组还按着：写进同一个手势里，它们不动、不松开
            val stay = others().filter { it.strokes.isNotEmpty() }; var ok = false
            val done = CountDownLatch(1); val ids = ids(); val count = strokes.size + stay.sumOf { it.strokes.size }
            try {
                StuckFingers.settle(); val up = strokes.mapIndexed { i, x -> x.continueStroke(path(listOf(at[i])), 0, 1, false) }
                val rest = stay.map { h -> h.strokes.mapIndexed { i, x -> x.continueStroke(path(listOf(h.at[i])), 0, 1, true) } }
                if (s.dispatchGesture(build(up + rest.flatten()), object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(g: GestureDescription?) { ok = true; done.countDown() }
                        override fun onCancelled(g: GestureDescription?) { StuckFingers.cancelled(s, count, ids); done.countDown() }
                    }, hand)) done.await(500, TimeUnit.MILLISECONDS)
                if (ok) stay.zip(rest).forEach { (h, l) -> h.strokes = l }
            } catch (_: Exception) { }
            if (!ok) for (h in stay) { h.strokes = emptyList(); h.down = false; h.lose(CANCELLED + StuckFingers.hint) }
            strokes = emptyList()
        }; held.remove(this) }
        pass?.let { TouchShield.endPass(s, it) }; pass = null
    }

    /** 插件没有动作时也盯着：太久没动、换了应用、弹出别的窗口、不再允许，都松开。 */
    private fun watch() {
        var seen = BridgeForeground.generation(); var checked = System.nanoTime()
        while (over == null) {
            try { Thread.sleep(if (route != null) 15 else 40) } catch (_: InterruptedException) { }
            dead?.let { release(it) }
            val t = System.nanoTime()
            if (t - last > IDLE) { if (Thread.holdsLock(turn)) continue; quiet(t, "超过 3 秒没有新的移动"); continue }
            // 正在走路线时看得勤一些，走的那条线程就不用自己停下来看
            val g = BridgeForeground.generation(); if (g == seen && t - checked < if (route != null) 45_000_000L else 300_000_000L) continue
            seen = g; checked = t
            val why = try { check(true) ?: CageRuntime.within(scope) { sight = CageRuntime.sight(s); blocked() } } catch (_: Exception) { "无法识别前台应用" }
            if (why != null) release(why)
        }
    }
    /** 长的移动正在走时不算没动静。 */
    private fun quiet(t: Long, why: String) = synchronized(turn) { if (over == null && System.nanoTime() - last > IDLE) { asked = why; lift(why) } }

    companion object {
        const val MAX = 10
        private const val STEP = 24; private const val MIN_STEP = 10
        private const val IDLE = 3_000_000_000L
        const val CANCELLED = "系统取消了本次手势，可能是您触摸了屏幕"
        private val held = java.util.concurrent.CopyOnWriteArrayList<HeldFingers>()
        /** 还按着的，没有就是空。 */
        val now: HeldFingers? get() = held.lastOrNull()
        /** 走系统手势通道的手指各自的编号，和系统分配的一样：总是用最小的空号。 */
        fun ids(): List<Int> = held.filter { !it.joined }.flatMap { it.slots }.sorted()
        /** 同一时间只能有一个手势在路上。先拿 turn 再拿它，不能反过来。 */
        private val stage = ReentrantLock(true)
        /** 手势的回执走单独的线程，界面忙的时候也不耽误。 */
        private val hand: Handler by lazy { Handler(HandlerThread("fds-fingers").apply { start() }.looper) }

        /** 按下。手指真的按下后才返回；没按下就抛出原因。已经按着的别的组不受影响。 */
        fun press(s: FdsAccessibilityService, points: List<Strokes.P>, scope: CageRuntime.Scope?, check: (Boolean) -> String?): HeldFingers {
            val joined = app.fds.launcher.TouchLink.ready()
            val h = synchronized(held) { val used = held.flatMap { it.slots }; val free = (0 until MAX).filter { it !in used }
                if (points.size > free.size) throw Lost("没有按下去：同时最多按 $MAX 根手指，已按着 ${used.size} 根。先松开用完的")
                HeldFingers(s, scope, check, free.take(points.size)).also { it.joined = joined; it.at = points; it.last = System.nanoTime(); held.add(it) } }
            synchronized(h.turn) { val why = try { h.send(Strokes.Piece(10, points.map { listOf(it) })) } catch (e: Throwable) { h.lift("没有按下去"); throw e }; if (why != null) { h.lift(why); throw Lost("没有按下去：$why") } }
            Thread({ h.watch() }, "fds-fingers-watch").apply { isDaemon = true; start() }
            return h
        }
        /** 别的点击、滑动要用屏幕：先松开。 */
        fun letGo(why: String) { held.forEach { it.release(why) } }
    }
}
