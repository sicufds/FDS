package app.fds.stage

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import app.fds.tools.screen.FdsAccessibilityService
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * 桌面舞台：在屏幕最上层画一层「不挡手指」的氛围特效。
 * 只用悬浮窗权限；特效层不接收触摸；右上角有一个小「✕」随时收起；最长 20 秒自动消失。
 */
object Stage {
    val EFFECTS = listOf("sakura", "snow", "stars", "fireworks", "glow")
    private val ui = Handler(Looper.getMainLooper())
    private var layer: View? = null
    private var closer: View? = null
    private var timeout: Runnable? = null

    // 这些应用上不显示特效（支付、银行、系统设置，免得遮挡或干扰）
    private val BLOCKED = listOf(
        "bank", "pay", "alipay", "wallet", "settings", "permissioncontroller",
        "packageinstaller", "securitycenter", "safecenter", "finance", "unionpay"
    )

    fun blockedNow(): Boolean {
        val pkg = FdsAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString()?.lowercase()
            ?: return false
        return BLOCKED.any { pkg.contains(it) }
    }

    /** 返回 null 表示成功，否则是失败原因。 */
    fun show(context: Context, effect: String, seconds: Int, text: String?): String? {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return "没有悬浮窗权限"
        if (effect !in EFFECTS) return "effect 只能是 " + EFFECTS.joinToString("/")
        if (blockedNow()) return "当前是支付/银行/系统设置类页面，不显示特效"
        val sec = seconds.coerceIn(2, 20)
        ui.post {
            clearNow(app)
            val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val view = EffectView(app, effect, text)
            val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                flags,
                PixelFormat.TRANSLUCENT
            )
            try {
                wm.addView(view, lp)
                layer = view
                val x = TextView(app).apply {
                    this.text = "✕"
                    setTextColor(Color.WHITE)
                    textSize = 16f
                    setPadding(28, 14, 28, 14)
                    setBackgroundColor(0x88000000.toInt())
                    setOnClickListener { clearNow(app) }
                }
                val xlp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.END
                    y = 120
                }
                wm.addView(x, xlp)
                closer = x
                val t = Runnable { clearNow(app) }
                timeout = t
                ui.postDelayed(t, sec * 1000L)
            } catch (e: Exception) {
                layer = null
                closer = null
            }
        }
        return null
    }

    fun clear(context: Context) {
        val app = context.applicationContext
        ui.post { clearNow(app) }
    }

    private fun clearNow(app: Context) {
        timeout?.let { ui.removeCallbacks(it) }
        timeout = null
        val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        for (v in listOf(layer, closer)) {
            if (v != null) {
                (v as? EffectView)?.stop()
                try { wm.removeView(v) } catch (e: Exception) { }
            }
        }
        layer = null
        closer = null
    }

    private class P(var x: Float, var y: Float, var vx: Float, var vy: Float, var r: Float, var life: Float, var c: Int)

    private class EffectView(context: Context, val effect: String, val banner: String?) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            setShadowLayer(8f, 0f, 2f, 0xCC000000.toInt())
        }
        private val ps = ArrayList<P>()
        private var running = true
        private var t = 0f
        private val rnd = Random(System.nanoTime())

        fun stop() { running = false }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f) return
            t += 0.016f
            when (effect) {
                "sakura", "snow" -> {
                    if (ps.size < 70 && rnd.nextFloat() < 0.5f) {
                        val pink = effect == "sakura"
                        ps.add(P(rnd.nextFloat() * w, -20f, (rnd.nextFloat() - 0.5f) * 2f,
                            2f + rnd.nextFloat() * 3f, (if (pink) 7f else 5f) + rnd.nextFloat() * 6f, 1f,
                            if (pink) 0xFFFFB7D5.toInt() else 0xFFFFFFFF.toInt()))
                    }
                    val it = ps.iterator()
                    while (it.hasNext()) {
                        val p = it.next()
                        p.x += p.vx + sin(t * 2 + p.y / 60f) * 1.2f
                        p.y += p.vy
                        paint.color = p.c
                        paint.alpha = 220
                        c.drawCircle(p.x, p.y, p.r, paint)
                        if (p.y > h + 20f) it.remove()
                    }
                }
                "stars" -> {
                    if (ps.size < 40 && rnd.nextFloat() < 0.3f) {
                        ps.add(P(rnd.nextFloat() * w, rnd.nextFloat() * h, 0f, 0f, 4f + rnd.nextFloat() * 6f, 1f, 0xFFFFF2A8.toInt()))
                    }
                    val it = ps.iterator()
                    while (it.hasNext()) {
                        val p = it.next()
                        p.life -= 0.012f
                        if (p.life <= 0f) { it.remove(); continue }
                        paint.color = p.c
                        paint.alpha = (255 * sin(p.life * 3.14159f)).toInt().coerceIn(0, 255)
                        c.drawCircle(p.x, p.y, p.r, paint)
                        c.drawRect(p.x - p.r * 2.2f, p.y - 1.5f, p.x + p.r * 2.2f, p.y + 1.5f, paint)
                        c.drawRect(p.x - 1.5f, p.y - p.r * 2.2f, p.x + 1.5f, p.y + p.r * 2.2f, paint)
                    }
                }
                "fireworks" -> {
                    if (rnd.nextFloat() < 0.025f) {
                        val cx = w * (0.2f + rnd.nextFloat() * 0.6f)
                        val cy = h * (0.15f + rnd.nextFloat() * 0.4f)
                        val col = Color.HSVToColor(floatArrayOf(rnd.nextFloat() * 360f, 0.6f, 1f))
                        for (i in 0 until 36) {
                            val a = i / 36f * 6.2832f
                            val sp = 3f + rnd.nextFloat() * 4f
                            ps.add(P(cx, cy, cos(a) * sp, sin(a) * sp, 4f, 1f, col))
                        }
                    }
                    val it = ps.iterator()
                    while (it.hasNext()) {
                        val p = it.next()
                        p.x += p.vx; p.y += p.vy; p.vy += 0.08f; p.vx *= 0.985f
                        p.life -= 0.014f
                        if (p.life <= 0f) { it.remove(); continue }
                        paint.color = p.c
                        paint.alpha = (255 * p.life).toInt().coerceIn(0, 255)
                        c.drawCircle(p.x, p.y, p.r, paint)
                    }
                }
                else -> {
                    val a = (0.5f + 0.5f * sin(t * 1.6f))
                    paint.shader = RadialGradient(w / 2, h / 2, h * 0.75f,
                        intArrayOf(0x00000000, 0x00B9A7FF, ((40 + 50 * a).toInt() shl 24) or 0xB9A7FF),
                        floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
                    paint.alpha = 255
                    c.drawRect(0f, 0f, w, h, paint)
                    paint.shader = null
                }
            }
            if (!banner.isNullOrBlank()) {
                text.textSize = w / 16f
                c.drawText(banner.take(24), w / 2, h * 0.18f, text)
            }
            if (running) postInvalidateOnAnimation()
        }
    }
}
