package app.fds.plugin

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.fds.ViewLook
import app.fds.core.kernel.SelfGuard
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.max
import kotlin.math.min

/** 图上的框，坐标按图自己的大小。手指拖一下加一个，点一下已有的就去掉。不碰界面，好核对。 */
internal class Marks(val w: Int, val h: Int, start: List<Box> = emptyList()) {
    class Box(val l: Float, val t: Float, val r: Float, val b: Float, val kind: Int)
    val list = ArrayList(start)
    /** 正在拖的那一个。 */
    var going: Box? = null; private set
    private var x0 = 0f; private var y0 = 0f
    private fun box(x: Float, y: Float, kind: Int): Box { val a = x.coerceIn(0f, w.toFloat()); val b = y.coerceIn(0f, h.toFloat()); return Box(min(x0, a), min(y0, b), max(x0, a), max(y0, b), kind) }
    fun down(x: Float, y: Float) { x0 = x.coerceIn(0f, w.toFloat()); y0 = y.coerceIn(0f, h.toFloat()); going = null }
    fun move(x: Float, y: Float, kind: Int) { going = box(x, y, kind) }
    /** small：两边都不到这么长的，算点了一下。 */
    fun up(x: Float, y: Float, kind: Int, small: Float) {
        going = null; val n = box(x, y, kind)
        if (n.r - n.l < small && n.b - n.t < small) { list.filter { x in it.l..it.r && y in it.t..it.b }.minByOrNull { (it.r - it.l) * (it.b - it.t) }?.let(list::remove); return }
        if (n.r - n.l >= 2 && n.b - n.t >= 2 && list.size < MAX) list.add(n)
    }
    fun cancel() { going = null }
    companion object { const val MAX = 200 }
}

/** 把一帧停在屏幕上，请用户用手指把东西框出来。只认用户的手，这期间智能体和插件都不能操作屏幕。 */
internal object PluginMark {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    /** 正在显示的那一层。 */
    @Volatile internal var showing: View? = null
        private set

    /** 只能在后台线程调用。返回空 = 用户跳过了这一张。 */
    @Synchronized fun ask(s: Context, title: String, f: Frame, names: List<String>, start: List<Marks.Box>, stopped: () -> Boolean): List<Marks.Box>? = SelfGuard.during {
        val end = CompletableFuture<List<Marks.Box>?>(); val wm = s.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val b = Bitmap.createBitmap(IntArray(f.w * f.h) { Frame.flip(f.px[it]) or (255 shl 24) }, f.w, f.h, Bitmap.Config.ARGB_8888); val marks = Marks(f.w, f.h, start)
        try {
            main.post { try { val v = page(s, title, b, marks, names) { end.complete(it) }
                wm.addView(v, WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE)); showing = v } catch (e: Exception) { end.completeExceptionally(e) } }
            while (true) { if (stopped()) throw IllegalStateException("已停止"); try { return@during end.get(200, TimeUnit.MILLISECONDS) } catch (_: TimeoutException) { } }
            @Suppress("UNREACHABLE_CODE") null
        } catch (e: java.util.concurrent.ExecutionException) { throw IllegalStateException("标框的画面没有显示出来") }
        finally { main.post { showing?.let { try { wm.removeViewImmediate(it) } catch (_: Exception) { } }; showing = null; b.recycle() } }
    }

    @SuppressLint("ViewConstructor")
    private class Panel(c: Context) : LinearLayout(c) { override fun dispatchTouchEvent(e: MotionEvent) = if (PluginFloat.byHand(e.flags, e.deviceId)) super.dispatchTouchEvent(e) else true }

    internal fun page(c: Context, title: String, b: Bitmap, marks: Marks, names: List<String>, done: (List<Marks.Box>?) -> Unit): View {
        val d = c.resources.displayMetrics.density; fun dp(n: Int) = (n * d).toInt()
        var kind = 0
        val sheet = Sheet(c, b, marks, names) { kind }
        // 横屏时文字和按钮靠右边，画面才够大
        val wide = c.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE; val full = LinearLayout.LayoutParams.MATCH_PARENT; val wrap = LinearLayout.LayoutParams.WRAP_CONTENT
        val head = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL
            addView(TextView(c).apply { text = title; textSize = 13f; maxLines = 2; setTextColor(ViewLook.hint(c)) })
            addView(TextView(c).apply { text = "拖一下，框住要找的东西。点一下框就移除"; textSize = 15f; setTextColor(ViewLook.text(c)); setPadding(0, dp(2), 0, dp(8)) }) }
        val kinds = LinearLayout(c).apply { orientation = if (wide) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL; val all = ArrayList<TextView>()
            fun paint() = all.forEachIndexed { i, v -> v.setTextColor(if (i == kind) ViewLook.onAccent(c) else ViewLook.text(c)); v.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 8 * d; if (i == kind) setColor(ViewLook.accent(c)) else setStroke(dp(1), ViewLook.stroke(c)) } }
            if (names.size > 1) names.forEachIndexed { i, n -> val v = TextView(c).apply { text = n; textSize = 14f; minHeight = dp(44); minWidth = dp(56); gravity = android.view.Gravity.CENTER; setPadding(dp(14), 0, dp(14), 0); setOnClickListener { kind = i; paint() } }; all.add(v)
                addView(v, LinearLayout.LayoutParams(if (wide) full else wrap, wrap).apply { if (wide) bottomMargin = dp(6) else marginEnd = dp(8) }) }; paint() }
        val foot = LinearLayout(c).apply { orientation = kinds.orientation; for (t in if (wide) listOf("框好了", "跳过这张") else listOf("跳过这张", "框好了")) addView(ViewLook.button(c, t == "框好了").apply { text = t; setOnClickListener { done(if (t == "框好了") marks.list.toList() else null) } }, if (wide) LinearLayout.LayoutParams(full, wrap) else LinearLayout.LayoutParams(0, wrap, 1f)) }
        return Panel(c).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL; setBackgroundColor(ViewLook.panel(c)); val side = dp(if (wide) 8 else 16); val edge = dp(8); setPadding(side, edge, side, edge)
            if (android.os.Build.VERSION.SDK_INT >= 30) setOnApplyWindowInsetsListener { v, i -> val r = i.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()); v.setPadding(side + r.left, edge + r.top, side + r.right, edge + r.bottom); i }
            if (wide) { addView(sheet, LinearLayout.LayoutParams(0, full, 1f).apply { marginEnd = dp(10) })
                addView(LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; addView(head); addView(ScrollView(c).apply { addView(kinds) }, LinearLayout.LayoutParams(full, 0, 1f)); addView(foot) }, LinearLayout.LayoutParams(dp(150), full)) }
            else { addView(head); if (names.size > 1) addView(HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(kinds) }); addView(sheet, LinearLayout.LayoutParams(full, 0, 1f).apply { topMargin = dp(8); bottomMargin = dp(4) }); addView(foot) }
        }
    }

    @SuppressLint("ViewConstructor")
    private class Sheet(c: Context, private val b: Bitmap, private val m: Marks, private val names: List<String>, private val kind: () -> Int) : View(c) {
        private val d = resources.displayMetrics.density; private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }; private val word = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * d }; private val fill = Paint(); private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
        private val k get() = min(width.toFloat() / m.w, height.toFloat() / m.h); private val ox get() = (width - m.w * k) / 2; private val oy get() = (height - m.h * k) / 2
        override fun onDraw(g: Canvas) {
            if (b.isRecycled || width == 0) return
            g.drawBitmap(b, null, RectF(ox, oy, ox + m.w * k, oy + m.h * k), smooth); val color = ViewLook.accent(context); val under = ViewLook.onAccent(context)
            for (x in m.list + listOfNotNull(m.going)) { val r = RectF(ox + x.l * k, oy + x.t * k, ox + x.r * k, oy + x.b * k); line.color = under; line.strokeWidth = 4 * d; g.drawRect(r, line); line.color = color; line.strokeWidth = 2 * d; g.drawRect(r, line)
                val n = names.getOrNull(x.kind).orEmpty(); if (n.isEmpty()) continue
                val wide = word.measureText(n) + 8 * d; val top = if (r.top - 18 * d >= oy) r.top - 18 * d else r.top; fill.color = color; g.drawRect(r.left, top, r.left + wide, top + 18 * d, fill); word.color = under; g.drawText(n, r.left + 4 * d, top + 13 * d, word) }
        }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { super.onLayout(changed, l, t, r, b)
            // 从屏幕边上开始拖时，别当成返回
            if (android.os.Build.VERSION.SDK_INT >= 29) systemGestureExclusionRects = listOf(Rect(0, 0, width, height)) }
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean { if (k <= 0) return true; val x = (e.x - ox) / k; val y = (e.y - oy) / k
            when (e.actionMasked) { MotionEvent.ACTION_DOWN -> m.down(x, y); MotionEvent.ACTION_MOVE -> m.move(x, y, kind()); MotionEvent.ACTION_UP -> m.up(x, y, kind(), 10 * d / k); MotionEvent.ACTION_CANCEL -> m.cancel() }
            invalidate(); return true }
    }
}
