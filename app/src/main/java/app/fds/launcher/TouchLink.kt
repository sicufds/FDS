package app.fds.launcher

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 触摸这条线在 FDS 这边的一头，另一头是 [ShellTouch]。只负责传话：哪些可以告诉插件、什么时候可以一起操作，由插件那边按权限决定。
 * 只有正在运行的插件用到时才连，用完就断。
 */
internal object TouchLink {
    /** 真实的手：kind 0 按下、1 松开、2 移动。at 和 System.nanoTime 是同一个钟。 */
    class Hand(val kind: Int, val id: Int, val x: Int, val y: Int, val at: Long)
    private class Live(val s: Socket, val i: DataInputStream, val o: DataOutputStream) { @Volatile var on = false; @Volatile var why = ""; @Volatile var over = false; val told = CountDownLatch(1) }
    @Volatile private var live: Live? = null
    private var arrived: CountDownLatch? = null
    private val out by lazy { Handler(HandlerThread("fds-touch-out", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY).apply { start() }.looper) }
    @Volatile var onHand: ((Hand) -> Unit)? = null
    @Volatile private var user: Any? = null
    private lateinit var ctx: Context

    /** 上一次想接过来时系统没让，原因留着；接成功过就清掉。 */
    @Volatile private var barred = ""
    /** 这台手机能做到什么。只看触摸屏的说明，不读手指，也不接过来。只能在后台线程调用。 */
    class Can(val protocol: String, val device: String, val most: Int, val byId: Boolean, val observe: Boolean, val concurrent: Boolean, val why: String)
    fun can(): Can {
        fun no(why: String) = Can("", "", 0, false, false, false, why)
        if (!BuiltInShell.ready()) return no(NEED)
        val text = try { BuiltInShell.run2("getevent -pl").second } catch (e: java.io.IOException) { return no(e.message ?: NEED) }
        val c = TouchMath.caps(text) ?: return no(TouchMath.why(text, emptyList()))
        return Can(if (c.way == TouchMath.Way.SLOTS) "B" else "A", c.name, c.most, c.way != TouchMath.Way.FRAMES, true, barred.isEmpty(), barred)
    }

    val open get() = live?.over == false
    /** 现在两边的手指合在一起发：插件的手势要从这条线走。 */
    val joined get() = live?.let { it.on && !it.over } == true
    val why get() = live?.why.orEmpty()

    /** 连上。失败时抛出，message 可以给用户看。只能在后台线程调用。 */
    @Synchronized fun start(c: Context, who: Any) {
        // 手指合在一起只有一条线，同一时间给一个插件用
        if (open && user != null && user !== who) throw IllegalStateException("另一个插件正在用「和用户一起操作」，等它停下再试")
        ctx = c.applicationContext; user = who; if (open) return
        if (!BuiltInShell.ready()) throw IllegalStateException(NEED)
        val l = CountDownLatch(1); arrived = l
        try { BuiltInShell.touch() } catch (e: java.io.IOException) { throw IllegalStateException(e.message ?: NEED) }
        if (!l.await(8, TimeUnit.SECONDS)) throw IllegalStateException("读触摸屏的那一头没有连上，再试一次")
        val v = live ?: throw IllegalStateException("没有连上，再试一次")
        ctx.getSystemService(DisplayManager::class.java).registerDisplayListener(turns, out); screen()
        v.told.await(5, TimeUnit.SECONDS); if (v.why.isNotEmpty() || v.over) { val w = v.why; stop(); throw IllegalStateException(w.ifEmpty { "没有连上，再试一次" }) }
    }

    /** 由 [BuiltInShell] 核对过身份后交过来。 */
    internal fun meet(s: Socket, i: DataInputStream, o: DataOutputStream) {
        val v = Live(s, i, o); live?.let(::end); live = v; s.soTimeout = 0; arrived?.countDown()
        Thread({ try { while (!v.over) when (i.readInt()) {
            TouchWire.HAND -> { val h = Hand(i.readInt(), i.readInt(), Math.round(i.readFloat()), Math.round(i.readFloat()), i.readLong()); try { onHand?.invoke(h) } catch (_: Exception) { } }
            TouchWire.JOINED -> { v.on = i.readInt() == 1; ShellWire.get(i, 1000); if (v.on) barred = ""; v.told.countDown() }
            TouchWire.WRONG -> { v.on = i.readInt() == 1; v.why = String(ShellWire.get(i, 1000)); if ("不让两边一起操作" in v.why) barred = v.why; v.told.countDown() }
            else -> throw java.io.IOException()
        } } catch (_: Exception) { } finally { end(v) } }, "fds-touch-hands").apply { isDaemon = true; start() }
        ping(v)
    }
    private fun end(v: Live) { v.over = true; v.on = false; v.told.countDown(); try { v.s.close() } catch (_: Exception) { }; if (live === v) live = null }
    private fun ping(v: Live) { if (v.over) return; say(v) { it.writeInt(TouchWire.PING) }; out.postDelayed({ ping(v) }, 500) }
    private fun say(v: Live, f: (DataOutputStream) -> Unit) { try { synchronized(v.o) { f(v.o); v.o.flush() } } catch (_: java.io.IOException) { end(v) } }

    private val turns = object : DisplayManager.DisplayListener { override fun onDisplayAdded(id: Int) {}; override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) { if (id == 0) screen() } }
    /** 屏幕竖着时多大、现在怎么转的。 */
    private fun screen() { val v = live ?: return; val d = ctx.getSystemService(DisplayManager::class.java).getDisplay(0) ?: return; val m = android.util.DisplayMetrics(); @Suppress("DEPRECATION") d.getRealMetrics(m); val t = d.rotation
        val (w, h) = if (t % 2 == 0) m.widthPixels to m.heightPixels else m.heightPixels to m.widthPixels; say(v) { it.writeInt(TouchWire.SCREEN); it.writeInt(w); it.writeInt(h); it.writeInt(t) } }

    /** 要不要把两边合在一起。用户的手还按着时，要等它离开才真正开始。 */
    @Volatile var wanted = false; private set
    fun join(on: Boolean) { wanted = on; val v = live ?: return; say(v) { it.writeInt(TouchWire.JOIN); it.writeInt(if (on) 1 else 0) } }
    private val parts = HashMap<Any, Map<Int, app.fds.tools.screen.Strokes.P>>()
    /** who 现在全部的手指；几组手指各报各的，合在一起发。编号不能重。返回 false = 现在发不出去。 */
    fun fingers(mine: Map<Int, app.fds.tools.screen.Strokes.P>, who: Any = this): Boolean = synchronized(parts) { if (mine.isEmpty()) parts.remove(who); val v = live ?: return false; if (!v.on && mine.isNotEmpty()) return false
        if (mine.isNotEmpty()) parts[who] = mine; val l = parts.values.flatMap { it.entries }.take(10)
        say(v) { o -> o.writeInt(TouchWire.FINGERS); o.writeInt(l.size); for ((n, p) in l) { o.writeInt(n); o.writeFloat(p.x.toFloat()); o.writeFloat(p.y.toFloat()) } }; !v.over }
    /** 要按下之前问：这一下走不走这条线。说好了一起操作、但用户的手还没离开过时，等一会儿；等不到就抛出。 */
    fun ready(): Boolean { if (!wanted) return false
        val end = System.nanoTime() + 1_500_000_000L; while (!joined) { if (!wanted || !open) return false; if (System.nanoTime() > end) throw app.fds.tools.screen.HeldFingers.Lost("先把手离开一下屏幕，插件才能和你一起操作"); Thread.sleep(8) }; return true }

    private val player by lazy { Handler(HandlerThread("fds-touch-play").apply { start() }.looper) }
    /** 把一个普通手势（点、滑、连点）照原样走一遍。done：走完了没有。 */
    fun play(g: android.accessibilityservice.GestureDescription, done: (Boolean) -> Unit): Boolean = player.post {
        class S(val from: Long, val to: Long, val m: android.graphics.PathMeasure, val still: app.fds.tools.screen.Strokes.P)
        val at = FloatArray(2); fun p() = app.fds.tools.screen.Strokes.P(at[0].toInt(), at[1].toInt())
        val l = (0 until minOf(10, g.strokeCount)).map { n -> val s = g.getStroke(n); val one = android.graphics.PathMeasure(android.graphics.Path(s.path).apply { rLineTo(1f, 1f) }, false); one.getPosTan(0f, at, null); S(s.startTime, s.startTime + s.duration, android.graphics.PathMeasure(s.path, false), p()) }
        val t0 = System.nanoTime(); val end = l.maxOf { it.to }; var ok = true
        while (ok) { val t = (System.nanoTime() - t0) / 1_000_000; if (t >= end) break
            ok = fingers(l.withIndex().filter { t >= it.value.from && t < it.value.to }.associate { (n, s) -> n to (if (s.m.length <= 0f) s.still else { s.m.getPosTan(s.m.length * (t - s.from) / maxOf(1, s.to - s.from), at, null); p() }) })
            java.util.concurrent.locks.LockSupport.parkNanos(4_000_000L) }
        // 最后停在终点再松开
        if (ok) l.withIndex().filter { it.value.to == end && it.value.m.length > 0f }.let { e -> if (e.isNotEmpty()) fingers(e.associate { (n, s) -> s.m.getPosTan(s.m.length, at, null); n to p() }) }
        fingers(emptyMap()); done(ok) }

    /** 只有正在用的那个能断开。 */
    @Synchronized fun quit(who: Any) { if (user === who) stop() }
    private fun stop() { user = null; onHand = null; wanted = false; synchronized(parts) { parts.clear() }; live?.let(::end); if (::ctx.isInitialized) ctx.getSystemService(DisplayManager::class.java).unregisterDisplayListener(turns) }
    const val NEED = "这个接口要用 FDS 自带的高级权限服务。先到「我的」→ 右上角齿轮 → 工具与扩展 → 高级权限，在最上面启动它（安卓 12 以上）"
}
