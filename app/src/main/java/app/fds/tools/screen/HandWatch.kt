package app.fds.tools.screen

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.ToolException

/** 人手多半还在不在屏幕上。只记时间，不碰手机。系统只告诉我们「按下了」，不告诉「抬起了」，所以按最后一次动静估计。 */
internal class HandClock {
    @Volatile private var touch = -1_000_000L
    @Volatile private var last = -1_000_000L
    fun touched(now: Long) { touch = now; last = now }
    /** 画面在滚：手按下之后不久的，算手还在划；早就没按过的，是应用自己在动。 */
    fun scrolled(now: Long) { if (busy(now) && now - touch in 0..DRAG) last = now }
    fun busy(now: Long) = now - last in 0 until QUIET
    fun since(at: Long) = touch >= at
    companion object { const val QUIET = 900L; const val DRAG = 6_000L }
}

/**
 * 人和 AI 一起用手机：知道用户的手刚碰过屏幕，AI 就先等一等，或者改用不碰屏幕的办法。
 * 只知道「碰了一下」，不知道碰的是哪里、哪个应用。只在 AI 动手机的这段时间开着。
 */
object HandWatch {
    /** 出现这几个字的结果不算失败，不计入「反复失败」。 */
    const val NOT_A_FAILURE = "这不算失败"
    const val BUSY = "用户的手正在用屏幕，这一步没有做，$NOT_A_FAILURE。可以先做不用碰屏幕的事，过几秒再试"
    const val CUT = "做到一半被用户的手打断了，可能只做了一部分，$NOT_A_FAILURE。重新看一下屏幕再决定要不要接着做"
    const val MOVED = "等用户的手离开时，画面已经变了，所以没有点，$NOT_A_FAILURE。重新看一下屏幕再接着做"
    private const val WAIT = 10_000L
    private const val IDLE = 60_000L
    private val clock = HandClock()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var view: View? = null
    private var host: AccessibilityService? = null
    @Volatile private var listening = false
    private fun now() = System.currentTimeMillis()

    /** 在自己的屏幕上时，用户的手碰不到它。 */
    fun busy() = app.fds.side.SideScreen.display == 0 && clock.busy(now())
    fun touchedSince(at: Long) = app.fds.side.SideScreen.display == 0 && clock.since(at)
    /** 系统取消了我们的手势，多半是手碰了屏幕。 */
    internal fun interrupted() = clock.touched(now())
    /** 无障碍服务收到画面滚动时调用，只在等手离开的时候。 */
    internal fun onScroll() { if (listening) clock.scrolled(now()) }

    private val off = Runnable { remove() }
    private fun remove() { val v = view ?: return; view = null; try { (v.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeViewImmediate(v) } catch (_: Exception) { }; host = null }

    /** 开始留意。一分钟没有再叫就自己关掉。 */
    fun arm(s: AccessibilityService) { main.post {
        main.removeCallbacks(off); main.postDelayed(off, IDLE)
        if (view != null && host === s) return@post
        remove()
        val v = View(s).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setOnTouchListener { _, e ->
                // 碰的是 FDS 自己的窗口（允许、停止这些按钮）时，系统会给出坐标；那不算在用别的应用
                if (e.actionMasked == MotionEvent.ACTION_OUTSIDE && app.fds.plugin.PluginFloat.byHand(e.flags, e.deviceId) && e.rawX == 0f && e.rawY == 0f) clock.touched(now())
                false } }
        val p = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START }
        try { (s.getSystemService(Context.WINDOW_SERVICE) as WindowManager).addView(v, p); view = v; host = s } catch (_: Exception) { }
    } }

    private fun listen(s: AccessibilityService, on: Boolean) { listening = on
        try { s.serviceInfo = s.serviceInfo.apply { eventTypes = if (on) eventTypes or AccessibilityEvent.TYPE_VIEW_SCROLLED else eventTypes and AccessibilityEvent.TYPE_VIEW_SCROLLED.inv() } } catch (_: Exception) { } }

    /**
     * 要用手势之前调用，只能在后台线程。手在屏幕上就等它离开，最多 10 秒；
     * 等的时候画面变了，原来的位置就不能信了，让 AI 重新看。
     */
    @Synchronized internal fun handsOff(s: FdsAccessibilityService) {
        arm(s); if (!busy()) return
        val was = ScreenChange.snap(s); val end = now() + WAIT
        listen(s, true)
        try { while (busy()) { if (now() > end) throw ToolException(ErrorCodes.EXECUTION_FAILED, BUSY); Thread.sleep(50) } }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); throw ToolException(ErrorCodes.EXECUTION_FAILED, "已停止") }
        finally { listen(s, false) }
        val then = ScreenChange.snap(s)
        if (!same(was, then)) throw ToolException(ErrorCodes.EXECUTION_FAILED, MOVED)
    }
    /** 只有时间、倒计时在跳，不算变。 */
    internal fun same(a: ScreenChange.Snap?, b: ScreenChange.Snap?): Boolean {
        if (a == null || b == null) return a == null && b == null
        if (a.sig == b.sig) return true
        if (a.pkg != b.pkg) return false
        val (new, gone) = ScreenChange.diff(a.texts, b.texts, 50, 50); return ScreenChange.numbersOnly(new, gone)
    }
}
