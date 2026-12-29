package app.fds

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import app.fds.tools.screen.FdsAccessibilityService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * AI 在操作手机时，屏幕四边亮一圈会呼吸的光，顶上一个小条“AI 正在操作手机 · 第 N 步”；
 * 做完了小条变成“✓ 做完了，手机交还给你”，几秒后连光一起淡出。
 * 用户一眼就知道 AI 还在不在动手机。不挡手指（点击会穿过去），截图识字时会先藏起来，不影响 AI 看屏幕。
 * 画在无障碍服务自己的浮层上：不需要悬浮窗权限，盖在所有应用上面。
 */
object WorkingGlow {
    const val KEY = "work_glow"

    /** 会动手机的工具：用到它们就亮起来。 */
    val OPERATING = setOf(
        "screen.tap", "screen.tap_point", "screen.tap_keys", "screen.long_press", "screen.swipe", "screen.scroll",
        "screen.back", "screen.nav", "screen.type_text", "device.open_app", "code.phone"
    )

    /** 这么久没再动手机，就当 AI 停手了（Claude 连接这种没有“任务结束”的情况）。 */
    const val IDLE_MS = 25_000L

    private val ui by lazy { Handler(Looper.getMainLooper()) }
    private var edge: EdgeView? = null
    private var pill: TextView? = null
    private var wm: WindowManager? = null
    private var pulse: ValueAnimator? = null
    @Volatile private var steps = 0
    @Volatile private var showing = false

    private val idle = Runnable { finish("AI 已停止操作，手机已恢复由您控制") }
    private val removeAll = Runnable { remove() }

    fun enabled(c: Context): Boolean = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getBoolean(KEY, true)

    // 1.9.91：AI 只是在后台改文件、跑代码（不碰屏幕）时，只在左上角放一个很小的提示，不挡视线；
    // 真要动屏幕了，才用四边发光 + 顶上大条这种显眼的提示。
    private var mini: TextView? = null
    private val miniOff = Runnable { removeMini() }

    private fun quiet(s: FdsAccessibilityService) {
        ui.post {
            try {
                if (showing) return@post // 已经在显眼模式，不重复
                if (mini == null) {
                    val w = s.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                    wm = w
                    val d = s.resources.displayMetrics.density
                    val t = TextView(s)
                    t.textSize = 10f
                    t.text = "● AI 正在后台执行"
                    t.setTextColor(ViewLook.text(s))
                    t.alpha = 0.85f
                    t.setPadding((7 * d).toInt(), (2 * d).toInt(), (7 * d).toInt(), (2 * d).toInt())
                    t.background = GradientDrawable().apply { cornerRadius = 999f; setColor(ViewLook.panel(s)) }
                    openTerminalOn(t)
                    val lp = params(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START, touchable = true)
                    lp.x = (6 * d).toInt()
                    lp.y = statusBar(s) + (2 * d).toInt()
                    w.addView(t, lp)
                    mini = t
                }
                ui.removeCallbacks(miniOff)
                ui.postDelayed(miniOff, 12_000)
            } catch (e: Throwable) { removeMini() }
        }
    }

    private fun removeMini() {
        try { mini?.let { wm?.removeView(it) } } catch (e: Throwable) { }
        mini = null
    }

    /** 每次要执行一个工具前调用：是动手机的就亮起来（已经亮着就把步数加一）；其它动作只在左上角小小提示。 */
    fun touch(toolId: String) {
        val s = FdsAccessibilityService.instance ?: return
        if (!enabled(s)) return
        if (toolId !in OPERATING) {
            // 1.9.100：AI 已经从动屏幕转到后台写代码、读文件了：醒目的光马上收起，换成左上角小提示。
            // 读屏、等待这类 screen.* 是操作手机的一部分，不算。
            if (showing && !toolId.startsWith("screen.")) ui.post { try { remove() } catch (e: Throwable) { } }
            ui.post { quiet(s) }
            return
        }
        ui.post { ui.removeCallbacks(miniOff); removeMini() }
        steps++
        val n = steps
        ui.post {
            try {
                ui.removeCallbacks(removeAll)
                ui.removeCallbacks(idle)
                show(s)
                pill?.text = "AI 正在操作手机 · 第 $n 步"
                ui.postDelayed(idle, IDLE_MS)
            } catch (e: Throwable) {
                remove()
            }
        }
    }

    /** 1.9.100：工具做完后调用。动屏幕的第一步就失败了（比如不允许打开那个应用），其实没动过手机，光马上收起。 */
    fun after(toolId: String, ok: Boolean) {
        if (ok || toolId !in OPERATING || steps > 1) return
        ui.post { try { remove() } catch (e: Throwable) { } }
    }

    /** 任务结束时调用。 */
    fun done(ok: Boolean = true) = finish(if (ok) "✓ AI 已完成操作，手机已恢复由您控制" else "AI 已停止操作，手机已恢复由您控制")

    private fun finish(text: String) {
        if (!showing) return
        ui.post {
            try {
                ui.removeCallbacks(idle)
                if (edge == null) return@post
                pulse?.cancel()
                pill?.text = text
                edge?.animate()?.alpha(0f)?.setDuration(900)?.start()
                ui.removeCallbacks(removeAll)
                ui.postDelayed(removeAll, 4_000)
            } catch (e: Throwable) {
                remove()
            }
        }
    }

    /**
     * 截图识字前先把光和小条藏起来，拍完再放回来，免得 AI 把“AI 正在操作手机”当成屏幕上的字，
     * 也免得光的呼吸被当成“屏幕变了”。必须在后台线程调用。
     */
    fun <T> hiddenFor(block: () -> T): T {
        if ((!showing && mini == null) || Looper.myLooper() == Looper.getMainLooper()) return block()
        val latch = CountDownLatch(1)
        ui.post {
            try { edge?.visibility = View.INVISIBLE; pill?.visibility = View.INVISIBLE; mini?.visibility = View.INVISIBLE } catch (e: Throwable) { }
            latch.countDown()
        }
        try { latch.await(300, TimeUnit.MILLISECONDS); Thread.sleep(80) } catch (e: InterruptedException) { }
        try {
            return block()
        } finally {
            ui.post { try { edge?.visibility = View.VISIBLE; pill?.visibility = View.VISIBLE; mini?.visibility = View.VISIBLE } catch (e: Throwable) { } }
        }
    }

    private fun show(s: FdsAccessibilityService) {
        if (edge != null) {
            edge?.animate()?.cancel()
            edge?.alpha = 1f
            if (pulse?.isRunning != true) startPulse()
            return
        }
        val w = s.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm = w
        val d = s.resources.displayMetrics.density

        val e = EdgeView(s, ViewLook.accent(s), d)
        w.addView(e, params(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, Gravity.FILL))
        edge = e

        val t = TextView(s)
        t.textSize = 13f
        t.setTextColor(ViewLook.text(s))
        t.setPadding((14 * d).toInt(), (6 * d).toInt(), (14 * d).toInt(), (6 * d).toInt())
        t.background = GradientDrawable().apply {
            cornerRadius = 999f
            setColor(ViewLook.panel(s))
            setStroke((1.5f * d).toInt().coerceAtLeast(1), ViewLook.accent(s))
        }
        openTerminalOn(t)
        val lp = params(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL, touchable = true)
        lp.y = statusBar(s) + (4 * d).toInt()
        w.addView(t, lp)
        pill = t
        showing = true
        startPulse()
    }

    private fun startPulse() {
        pulse?.cancel()
        pulse = ValueAnimator.ofFloat(0.45f, 1f).apply {
            duration = 1400
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { a -> edge?.glow = a.animatedValue as Float; edge?.invalidate() }
            start()
        }
    }

    private fun remove() {
        removeMini()
        try { pulse?.cancel() } catch (e: Throwable) { }
        pulse = null
        val w = wm
        try { edge?.let { w?.removeView(it) } } catch (e: Throwable) { }
        try { pill?.let { w?.removeView(it) } } catch (e: Throwable) { }
        edge = null
        pill = null
        showing = false
        steps = 0
    }

    /**
     * 1.9.141：长按或连点三下提示条，打开 FDS 的实时终端，看 AI（包括远程伙伴）正在做的每一步。
     * 只有提示条本身接收触摸，四边的光仍然不挡手指。
     */
    private fun openTerminalOn(v: TextView) {
        val taps = ArrayList<Long>()
        v.setOnLongClickListener { try { FdsNav.open(v.context, "term") } catch (e: Throwable) { }; true }
        v.setOnClickListener {
            val n = System.currentTimeMillis()
            taps.removeAll { n - it > 700 }
            taps.add(n)
            if (taps.size >= 3) { taps.clear(); try { FdsNav.open(v.context, "term") } catch (e: Throwable) { } }
        }
    }

    private fun params(width: Int, height: Int, gravity: Int, touchable: Boolean = false): WindowManager.LayoutParams {
        val lp = WindowManager.LayoutParams(
            width, height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = gravity
        if (Build.VERSION.SDK_INT >= 28) lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        if (Build.VERSION.SDK_INT >= 30) lp.fitInsetsTypes = 0
        return lp
    }

    private fun statusBar(c: Context): Int {
        val id = c.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) c.resources.getDimensionPixelSize(id) else (24 * c.resources.displayMetrics.density).toInt()
    }

    /** 屏幕四边的一圈光：外面亮、往里渐渐变淡，跟着手机的圆角走。 */
    private class EdgeView(c: Context, private val color: Int, private val d: Float) : View(c) {
        var glow = 1f
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val radius = 30 * d
            val r = (color shr 16) and 0xFF
            val g = (color shr 8) and 0xFF
            val b = color and 0xFF
            val pink = android.graphics.Color.rgb(255, 150, 200)
            // 由外向内画几圈，越往里越淡
            for (i in 0 until 6) {
                val inset = (i * 2.2f + 1.5f) * d
                val alpha = ((1f - i / 6f) * 200 * glow).toInt().coerceIn(0, 255)
                paint.strokeWidth = 2.6f * d
                paint.shader = LinearGradient(0f, 0f, w, h,
                    android.graphics.Color.argb(alpha, r, g, b),
                    android.graphics.Color.argb(alpha, android.graphics.Color.red(pink), android.graphics.Color.green(pink), android.graphics.Color.blue(pink)),
                    Shader.TileMode.CLAMP)
                rect.set(inset, inset, w - inset, h - inset)
                canvas.drawRoundRect(rect, (radius - inset).coerceAtLeast(4 * d), (radius - inset).coerceAtLeast(4 * d), paint)
            }
        }
    }
}
