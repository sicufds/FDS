package app.fds.side

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import app.fds.Skin
import app.fds.launcher.BuiltInShell
import app.fds.plugin.PluginFloat

/** 看 AI 自己的屏幕，也能伸手帮一下。只认用户的手：智能体点这个页面没有反应，不能绕过那块屏幕上的权限判断。 */
class SideViewActivity : Activity() {
    private var side: SideScreen.Side? = null
    @Volatile private var running = false
    private val hands = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "fds-side-hand").apply { isDaemon = true } }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (intent.getBooleanExtra("close", false)) {
            // 通知可能是旧的：只关它写的那一块，那一块已经换过就什么都不关
            val who = intent.getStringExtra("subject").orEmpty(); val id = intent.getIntExtra("screen", -1)
            if (SideScreen.of(who)?.id == id && id >= 0) Thread({ SideScreen.close(who, "用户已关闭独立屏幕") }, "fds-side-close").start() else say("该屏幕已关闭")
            finish(); return }
        val s = SideScreen.list().maxByOrNull { it.used } ?: run { say("该屏幕已关闭"); finish(); return }
        side = s; setContentView(page(s))
    }
    override fun onDestroy() { hands.shutdown(); super.onDestroy() }
    private fun say(t: String) = android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_SHORT).show()

    internal fun page(s: SideScreen.Side): View {
        val k = Skin.of(this); val d = resources.displayMetrics.density; fun dp(v: Int) = (v * d).toInt()
        fun round(color: Int, edge: Int = 0) = android.graphics.drawable.GradientDrawable().apply { setColor(color); cornerRadius = 14 * d; if (edge != 0) setStroke(maxOf(1, d.toInt()), edge) }
        fun label(t: String, size: Float, color: Int) = TextView(this).apply { text = t; textSize = size; setTextColor(color) }
        fun button(t: String, main: Boolean, go: () -> Unit) = label(t, 15f, if (main) k.onPrimary else k.ink).apply { gravity = Gravity.CENTER; minHeight = dp(48); setPadding(dp(16), 0, dp(16), 0)
            background = if (main) round(k.primary) else round(k.card, k.outline); setOnClickListener { go() } }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(k.bg); fitsSystemWindows = true; setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(label(s.name + " 的屏幕", 20f, k.ink).apply { typeface = android.graphics.Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER })
            addView(label("如需协助，可直接点击画面", 13f, k.muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(10)) })
            addView(Picture(this@SideViewActivity, s, k).also { it.id = PICTURE }, LinearLayout.LayoutParams(-1, 0, 1f))
            val field = EditText(this@SideViewActivity).apply { hint = "代为输入：请先点击画面中的输入框"; textSize = 15f; setTextColor(k.ink); setHintTextColor(k.muted); background = round(k.card, k.outline); setPadding(dp(14), 0, dp(14), 0); minHeight = dp(48); isSingleLine = true }
            addView(LinearLayout(this@SideViewActivity).apply { setPadding(0, dp(12), 0, 0)
                addView(field, LinearLayout.LayoutParams(0, dp(48), 1f)); addView(button("填写", true) { val t = field.text.toString(); if (t.isNotEmpty() && findViewById<Picture>(PICTURE)?.fresh != true) say("画面已中断，未填写。请等待画面恢复") else if (t.isNotEmpty()) hands.execute { val ok = SideScreen.typeByUser(s, t); runOnUiThread { if (ok) field.setText("") else say("未找到输入框，请先点击画面中的输入框") } } }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) }) })
            addView(button("关闭该屏幕", false) { Thread({ SideScreen.close(s.subject, "用户已关闭独立屏幕") }, "fds-side-close").start(); finish() }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
    }

    override fun onStart() { super.onStart(); val s = side ?: return; val v = findViewById<View>(PICTURE) as? Picture ?: return; running = true
        Thread({ while (running) { val t = System.currentTimeMillis()
            if (SideScreen.of(s.subject) !== s) { runOnUiThread { if (!isFinishing) { say("该屏幕已关闭"); finish() } }; break }
            try { BuiltInShell.frame(s.id, 70)?.let { b -> BitmapFactory.decodeByteArray(b, 0, b.size)?.let(v::show) } } catch (_: Exception) { }
            v.check()
            Thread.sleep((300 - (System.currentTimeMillis() - t)).coerceIn(50, 300)) } }, "fds-side-view").apply { isDaemon = true }.start() }
    override fun onStop() { running = false; super.onStop() }

    internal inner class Picture(c: Context, private val s: SideScreen.Side, private val k: Skin) : View(c) {
        @Volatile private var bmp: Bitmap? = null; private val box = Rect(); private val p = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        private var x0 = 0f; private var y0 = 0f; private var t0 = 0L; private var mine = false
        init { contentDescription = s.name + " 的屏幕画面" }
        /** 最后一次取到画面的时间。取不到新画面时，看到的已经不是现在的样子，不能再把点击发过去。 */
        @Volatile private var at = 0L; @Volatile private var stale = false
        internal val fresh get() = bmp != null && android.os.SystemClock.elapsedRealtime() - at < STALE_MS
        fun show(b: Bitmap) { bmp = b; at = android.os.SystemClock.elapsedRealtime(); stale = false; postInvalidateOnAnimation() }
        fun check() { val old = bmp != null && !fresh; if (old != stale) { stale = old; postInvalidateOnAnimation() } }
        override fun onDraw(c: Canvas) {
            val w = s.metrics.widthPixels.toFloat(); val h = s.metrics.heightPixels.toFloat(); val z = minOf(width / w, height / h)
            val bw = (w * z).toInt(); val bh = (h * z).toInt(); box.set((width - bw) / 2, (height - bh) / 2, (width + bw) / 2, (height + bh) / 2)
            p.color = k.card; c.drawRect(box, p); val b = bmp
            if (b != null) c.drawBitmap(b, null, box, p) else { p.color = k.muted; p.textSize = 14 * resources.displayMetrics.density; p.textAlign = Paint.Align.CENTER; c.drawText("暂无画面", box.exactCenterX(), box.exactCenterY(), p) }
            if (b != null && stale) { p.color = 0xB0000000.toInt(); c.drawRect(box, p); p.color = android.graphics.Color.WHITE; p.textSize = 14 * resources.displayMetrics.density; p.textAlign = Paint.Align.CENTER; c.drawText("画面已中断，操作暂停", box.exactCenterX(), box.exactCenterY(), p) }
            p.style = Paint.Style.STROKE; p.strokeWidth = resources.displayMetrics.density; p.color = k.outline; c.drawRect(box, p); p.style = Paint.Style.FILL
        }
        private fun sx(x: Float) = ((x - box.left) * s.metrics.widthPixels / maxOf(1, box.width())).toInt()
        private fun sy(y: Float) = ((y - box.top) * s.metrics.heightPixels / maxOf(1, box.height())).toInt()
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { mine = fresh && PluginFloat.byHand(e.flags, e.deviceId) && box.contains(e.x.toInt(), e.y.toInt()); x0 = e.x; y0 = e.y; t0 = e.eventTime }
                MotionEvent.ACTION_UP -> if (mine && fresh && PluginFloat.byHand(e.flags, e.deviceId)) { val a = intArrayOf(sx(x0), sy(y0), sx(e.x), sy(e.y)); val ms = e.eventTime - t0; hands.execute { SideScreen.byUser(s, a[0], a[1], a[2], a[3], ms) } }
            }
            return true
        }
    }
    private companion object { val PICTURE = View.generateViewId(); const val STALE_MS = 2_000L }
}
