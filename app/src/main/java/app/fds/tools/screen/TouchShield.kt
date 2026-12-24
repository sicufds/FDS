package app.fds.tools.screen

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 屏蔽人手触摸（可选，默认关）：给交给 AI 用、触屏会自己乱点的手机用。
 * 全屏盖一层透明罩吃掉手指的触摸；FDS 自己发点击/滑动时临时放行，做完立刻恢复。
 * 解除：按住底部小条 5 秒（误触通常很短），或在设置里关。
 */
object TouchShield {
    const val KEY = "touch_shield"
    private const val HOLD_MS = 5000L
    private val main = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var lp: WindowManager.LayoutParams? = null
    private var holding = false
    private var release: Runnable? = null
    private val passes = mutableSetOf<Any>()

    fun enabled(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getBoolean(KEY, false)

    fun setEnabled(c: Context, on: Boolean) {
        if (!on) { releaseForUser(c); return }
        check(Looper.myLooper() == Looper.getMainLooper())
        val s = FdsAccessibilityService.instance ?: return
        show(s)
        c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().putBoolean(KEY, view != null).apply()
    }

    /** Never restore after a process/service restart. A human must be able to answer prompts. */
    fun releaseForUser(c: Context) {
        val prefs = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        if (prefs.contains(KEY)) prefs.edit().remove(KEY).apply()
        if (Looper.myLooper() == Looper.getMainLooper()) hide() else main.post { hide() }
    }

    private fun wm(s: Context) = s.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private fun show(s: AccessibilityService) {
        if (view != null) return
        val dp = s.resources.displayMetrics.density
        val root = FrameLayout(s)
        root.setBackgroundColor(Color.argb(18, 80, 60, 180))
        val bar = TextView(s).apply {
            text = "AI 操作中 · 已屏蔽触摸 · 按住这里 5 秒解除"
            setTextColor(Color.WHITE)
            textSize = 12f
            setBackgroundColor(Color.argb(150, 40, 30, 90))
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
        }
        val unlock = Runnable { if (holding && view === root) releaseForUser(s) }
        release = unlock
        bar.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    holding = true
                    main.removeCallbacks(unlock)
                    main.postDelayed(unlock, HOLD_MS)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    holding = false
                    main.removeCallbacks(unlock)
                }
            }
            true
        }
        root.addView(bar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = (56 * dp).toInt() })
        root.setOnTouchListener { _, _ -> true }   // 吃掉其他所有触摸
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT)
        try { wm(s).addView(root, p); view = root; lp = p } catch (_: Exception) { }
    }

    private fun hide() {
        release?.let { main.removeCallbacks(it) }
        release = null
        holding = false
        passes.clear()
        val v = view ?: return
        view = null
        lp = null
        try { wm(v.context).removeViewImmediate(v) } catch (_: Exception) {
            v.visibility = View.GONE
        }
    }

    private fun setTouchable(s: Context, touchable: Boolean) {
        val v = view ?: return
        val p = lp ?: return
        p.flags = if (touchable) p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            else p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try { wm(s).updateViewLayout(v, p) } catch (_: Exception) { releaseForUser(s) }
    }

    /** Never dispatch over a manual unlock in progress. Pair callbacks by input ticket. */
    fun beginPass(s: Context, ticket: Any): Boolean {
        if (!enabled(s)) return true
        val latch = CountDownLatch(1)
        var ok = false
        val start = Runnable {
            try {
                if (!holding && view != null && enabled(s)) {
                    passes.add(ticket)
                    setTouchable(s, false)
                    ok = view != null
                    main.postDelayed({ if (ticket in passes) releaseForUser(s) }, 10000L)
                }
            } finally { latch.countDown() }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) start.run()
        else if (!main.post(start) || !latch.await(300, TimeUnit.MILLISECONDS)) return false
        return ok
    }

    fun endPass(s: Context, ticket: Any) {
        main.post {
            if (passes.remove(ticket) && passes.isEmpty()) setTouchable(s, true)
        }
    }
}
