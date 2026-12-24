package app.fds.plugin

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.fds.FdsApp
import app.fds.MainActivity
import app.fds.MaxHeightScrollView
import app.fds.OptionalPackage
import app.fds.Skin
import app.fds.ViewLook
import kotlin.math.abs

/**
 * 插件浮窗：插件多半是用来操作别的应用的，所以要能在别的应用里开始和停止。
 * 收起时是一个小圆钮：点一下运行，再点一下停止，按住展开，拖动换位置。
 * 只认用户的手指：智能体的点击到不了这里，插件仍然只有用户能启动。
 */
class PluginFloatService : Service() {
    private lateinit var wm: WindowManager
    private val ui = Handler(Looper.getMainLooper())
    private var shell: FloatShell? = null
    private var lp: WindowManager.LayoutParams? = null
    private var label: TextView? = null
    private var id: String? = null
    private var open = true
    private var choosing = false
    private var wasRunning = false
    private var drawn: Any? = null

    override fun onBind(i: Intent?): IBinder? = null
    override fun onCreate() { super.onCreate(); wm = getSystemService(WindowManager::class.java); now = this }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        foreground()
        if (i?.action == CLOSE) { close(); return START_NOT_STICKY }
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY }
        id = pick(this, i?.getStringExtra(ID)); val run = i?.getBooleanExtra(RUN, false) == true
        open = !run; choosing = false; wasRunning = PluginConsole.running
        if (run) start() else draw(); ui.removeCallbacks(tick); ui.post(tick)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (now === this) now = null
        ui.removeCallbacksAndMessages(null); drop(shell); drop(label); shell = null; label = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); hush(); drawn = null; draw() }

    /** 关掉浮窗时，它启动的插件也停下，不留一个看不见的在跑。 */
    private fun close() { if (PluginConsole.running) (application as FdsApp).runner.cancel(); stopSelf() }

    private fun drop(v: View?) { if (v != null) try { wm.removeView(v) } catch (_: Exception) { } }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private val tick = object : Runnable {
        override fun run() {
            val on = PluginConsole.running
            if (wasRunning && !on) { if (!open) say(PluginFloat.outcome()) }
            wasRunning = on
            // 手指正按着时不重画，不然一直有输出的插件点不到「停止」
            if (shell?.touching != true) draw()
            ui.postDelayed(this, 250)
        }
    }

    /** 状态没变就不重画。 */
    private fun draw() {
        val p = id?.let { Plugins.get(this, it) }
        val panel = if (PluginConsole.running && PluginConsole.of == id) PluginPanel.now else null
        val state = PluginFloat.State(p?.manifest?.title, PluginConsole.running, if (panel == null && PluginConsole.of == id) PluginFloat.tail() else emptyList(), if (choosing) Plugins.all(this).filter { Plugins.code(this, it.id).isNotBlank() }.map { it.id to it.manifest.title } else null, panel)
        val key = if (open) state else state.running to (panel != null); if (drawn == key && shell != null) return
        val moved = shell?.wide != open || drawn == null; drawn = key
        val s = shell ?: FloatShell(this, { x, y -> move(x, y) }).also { shell = it }
        s.wide = open; s.tap = if (open) null else if (panel != null) ({ hush(); open = true; draw() }) else ({ if (PluginConsole.running) stop() else start() }); s.hold = if (open) null else ({ hush(); open = true; draw() })
        s.show(if (open) PluginFloat.card(this, state, object : PluginFloat.Acts {
            override fun toggle() { if (PluginConsole.running) stop() else start() }
            override fun choose() { choosing = !choosing; draw() }
            override fun pick(id: String) { this@PluginFloatService.id = id; remember(this@PluginFloatService, id); choosing = false; draw() }
            override fun fold() { open = false; draw() }
            override fun close() = this@PluginFloatService.close()
            override fun fds() { open = false; draw(); startActivity(Intent(this@PluginFloatService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }) else PluginFloat.dot(this, state.running))
        val w = if (open) minOf((resources.displayMetrics.widthPixels * 0.86).toInt(), dp(320)) else dp(PluginFloat.DOT)
        val a = lp ?: params().also { it.x = at?.first ?: dp(12); it.y = at?.second ?: dp(160); lp = it }
        a.width = w; a.height = if (open) ViewGroup.LayoutParams.WRAP_CONTENT else w
        if (moved) keepInside(a)
        try { if (s.isAttachedToWindow || s.parent != null) wm.updateViewLayout(s, a) else wm.addView(s, a) } catch (_: Exception) { stopSelf() }
        // 展开后才知道有多高，再收回屏幕里一次
        if (open) s.post { if (open) { val y = a.y; keepInside(a); if (a.y != y) try { wm.updateViewLayout(s, a) } catch (_: Exception) { } } }
    }

    private fun params() = WindowManager.LayoutParams(0, 0, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START }

    private fun keepInside(a: WindowManager.LayoutParams) {
        val m = resources.displayMetrics; val h = if (open) maxOf(shell?.height ?: 0, dp(180)) else dp(PluginFloat.DOT)
        a.x = a.x.coerceIn(0, maxOf(0, m.widthPixels - a.width)); a.y = a.y.coerceIn(0, maxOf(0, m.heightPixels - h))
    }

    private fun move(dx: Int, dy: Int) {
        val a = lp ?: return; val s = shell ?: return; hush()
        a.x += dx; a.y += dy; keepInside(a); at = a.x to a.y
        try { wm.updateViewLayout(s, a) } catch (_: Exception) { }
    }

    /** 插件要显示界面：展开。 */
    private fun raise(want: String) { if (id != want) { id = want; remember(this, want) }; choosing = false; open = true; hush(); draw() }

    private fun stop() { (application as FdsApp).runner.cancel() }

    private fun start() {
        val p = id?.let { Plugins.get(this, it) }; hush()
        if (p == null) { open = true; choosing = true; draw(); return }
        // 先收起来，不挡着下面的应用；等手指离开、前台回到那个应用再开始
        open = false; draw()
        ui.postDelayed({ if (now === this) PluginFloat.run(this, p, Plugins.code(this, p.id))?.let { say(it) } }, 300)
    }

    /** 圆钮旁边的一行字，几秒后自己消失；点它看全部。可以点的窗口才不会挡住系统对下面应用的触摸检查。 */
    private fun say(text: String) {
        hush(); val a = lp ?: return; val s = Skin.of(this); val m = resources.displayMetrics
        val v = TextView(this).apply {
            this.text = text; textSize = 13f; setTextColor(s.ink); maxLines = 3; ellipsize = TextUtils.TruncateAt.END; maxWidth = dp(240); setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply { setColor(s.card); cornerRadius = dp(12).toFloat(); setStroke(dp(1), s.cardEdge) }
            setOnClickListener { hush(); open = true; draw() }
        }
        v.measure(View.MeasureSpec.makeMeasureSpec(dp(240), View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
        val q = params(); q.width = v.measuredWidth; q.height = v.measuredHeight; val gap = dp(8)
        q.x = if (a.x + a.width + gap + q.width <= m.widthPixels) a.x + a.width + gap else maxOf(0, a.x - gap - q.width); q.y = a.y
        try { wm.addView(v, q); label = v; ui.postDelayed(quiet, 5_000) } catch (_: Exception) { }
    }
    private val quiet = Runnable { hush() }
    private fun hush() { ui.removeCallbacks(quiet); drop(label); label = null }

    private fun foreground() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "插件浮窗", NotificationManager.IMPORTANCE_LOW))
        val off = PendingIntent.getService(this, 2, Intent(this, PluginFloatService::class.java).setAction(CLOSE), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("插件浮窗已打开").setContentText("点圆钮运行或停止，按住展开").setOngoing(true)
            .addAction(Notification.Action.Builder(null, "关闭浮窗", off).build()).build()
        if (android.os.Build.VERSION.SDK_INT >= 34) startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(NOTE, n)
    }

    /** 测试用：现在在屏幕上的位置。 */
    internal fun bounds(): android.graphics.Rect? = shell?.takeIf { it.isLaidOut }?.let { v -> val p = IntArray(2); v.getLocationOnScreen(p); android.graphics.Rect(p[0], p[1], p[0] + v.width, p[1] + v.height) }
    internal val folded get() = !open
    internal fun root(): View? = shell

    companion object {
        private const val CHANNEL = "plugin_float"; private const val NOTE = 7297
        private const val CLOSE = "app.fds.FLOAT_CLOSE"; private const val ID = "id"; private const val RUN = "run"; private const val LAST = "plugin_float"
        @Volatile internal var now: PluginFloatService? = null
        /** 上次放的位置，关了再开还在那里。 */
        private var at: Pair<Int, Int>? = null

        private fun prefs(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        private fun remember(c: Context, id: String) { prefs(c).edit().putString(LAST, id).apply() }
        /** 没指明就用上次那个；没有就用第一个写了代码的。 */
        private fun pick(c: Context, want: String?): String? {
            want?.let { remember(c, it); return it }
            val all = Plugins.all(c).filter { Plugins.code(c, it.id).isNotBlank() }; val last = prefs(c).getString(LAST, null)
            return (all.firstOrNull { it.id == last } ?: all.firstOrNull())?.id
        }

        /** 插件的界面要用浮窗。从 FDS 页面里运行时浮窗可能还没开。 */
        fun raise(c: Context, id: String) { Handler(Looper.getMainLooper()).post { val s = now; if (s != null) s.raise(id) else try { c.startForegroundService(Intent(c, PluginFloatService::class.java).putExtra(ID, id)) } catch (_: Exception) { } } }
        /** 打开了用户选好的应用：收成圆钮直接运行。返回有没有开始。 */
        fun auto(c: Context, id: String): Boolean = Settings.canDrawOverlays(c) && try { c.startForegroundService(Intent(c, PluginFloatService::class.java).putExtra(ID, id).putExtra(RUN, true)); true } catch (_: Exception) { false }
        fun dismiss() { now?.stopSelf() }

        /** 打开浮窗并让 FDS 退到后面。返回要告诉用户的话；空表示已经打开。 */
        fun open(c: Context, id: String?): String? {
            if (!Settings.canDrawOverlays(c)) return try {
                c.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + c.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "先允许 FDS「显示在其他应用上层」，回来再点一次「浮窗」。"
            } catch (_: Exception) { "请到系统设置的应用信息里，允许 FDS「显示在其他应用上层」。" }
            return try {
                c.startForegroundService(Intent(c, PluginFloatService::class.java).putExtra(ID, id))
                var x: Context? = c; while (x is ContextWrapper && x !is Activity) x = x.baseContext
                (x as? Activity)?.moveTaskToBack(true); null
            } catch (_: Exception) { "浮窗没有打开，请再试一次。" }
        }
    }
}

/** 浮窗的外壳：拖动、点一下、按住。不是用户手指发出的触摸一律不理。 */
internal class FloatShell(c: Context, private val move: (Int, Int) -> Unit) : FrameLayout(c) {
    var wide = true
    var tap: (() -> Unit)? = null
    var hold: (() -> Unit)? = null
    private val slop = ViewConfiguration.get(c).scaledTouchSlop
    private var x0 = 0f; private var y0 = 0f; private var dragging = false; private var held = false; private var top = false
    private val press = Runnable { if (!dragging) { held = true; hold?.invoke() } }

    fun show(v: View) {
        // 里面的按钮不给读屏和智能体列出来；外壳本身要留着，系统才认得出这个窗口是 FDS 的
        v.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        removeAllViews(); addView(v, LayoutParams(LayoutParams.MATCH_PARENT, if (wide) LayoutParams.WRAP_CONTENT else LayoutParams.MATCH_PARENT))
    }
    var touching = false
        private set
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (!PluginFloat.byHand(e.flags, e.deviceId)) return true
        touching = e.actionMasked != MotionEvent.ACTION_UP && e.actionMasked != MotionEvent.ACTION_CANCEL
        return super.dispatchTouchEvent(e)
    }
    private fun down(e: MotionEvent) { x0 = e.rawX; y0 = e.rawY; dragging = false; held = false; top = !wide || e.y < 52 * resources.displayMetrics.density }
    private fun drag(e: MotionEvent): Boolean {
        if (!top || held) return false
        val dx = (e.rawX - x0).toInt(); val dy = (e.rawY - y0).toInt()
        if (!dragging && (abs(dx) > slop || abs(dy) > slop)) { dragging = true; removeCallbacks(press) }
        if (dragging) { move(dx, dy); x0 = e.rawX; y0 = e.rawY }
        return dragging
    }
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean = when (e.actionMasked) { MotionEvent.ACTION_DOWN -> { down(e); false }; MotionEvent.ACTION_MOVE -> drag(e); else -> false }
    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> if (hold != null) postDelayed(press, ViewConfiguration.getLongPressTimeout().toLong())
            MotionEvent.ACTION_MOVE -> drag(e)
            MotionEvent.ACTION_UP -> { removeCallbacks(press); if (!dragging && !held) tap?.invoke() }
            MotionEvent.ACTION_CANCEL -> removeCallbacks(press)
        }
        return true
    }
}

internal object PluginFloat {
    const val DOT = 48
    data class State(val title: String?, val running: Boolean, val lines: List<String>, val list: List<Pair<String, String>>?, /** 插件自己的界面。 */ val panel: List<PluginPanel.Item>? = null)
    interface Acts { fun toggle(); fun choose(); fun pick(id: String); fun fold(); fun close(); fun fds() }

    /** 无障碍服务发出的触摸带有 0x800 标记，设备号是 0。 */
    fun byHand(flags: Int, device: Int) = flags and 0x800 == 0 && device != 0

    /** 插件页和浮窗用同一个入口。返回没能开始的原因；空表示已经交给任务。 */
    fun run(c: Context, p: Plugins.Plugin, code: String): String? {
        val app = c.applicationContext as FdsApp
        if (PluginConsole.running) return "另一个插件还在运行，先停止它。"
        if (code.isBlank()) return "这个插件还没有写代码。"
        if (PluginPermission.MODEL in p.manifest.permissions && !OptionalPackage.MODEL.ready(c)) return "它要用「${ModelRunner.NAME}」，请先在 FDS 的插件页里下载。"
        PluginConsole.begin(p.id)
        app.runner.startPlugin(PluginRun(p, code)) { r -> if (PluginConsole.running && !app.runner.running) PluginConsole.refuse(r) }
        return null
    }

    fun outcome(): String { val r = PluginConsole.result
        return if (r == null || r == PluginSession.STOPPED) "已停止" else if (r.ok) PluginConsole.lines.lastOrNull()?.take(200) ?: "运行完成" else (if (r.line > 0) "第 ${r.line} 行：" else "") + r.message }
    fun tail(): List<String> = PluginConsole.lines.takeLast(8).map { it.take(300) } + if (!PluginConsole.running && PluginConsole.result != null) listOf(outcome().let { if (PluginConsole.result!!.ok) "运行完成" else it }) else emptyList()

    fun dot(c: Context, running: Boolean): View {
        val s = Skin.of(c)
        return object : View(c) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(g: Canvas) {
                val r = width / 2f; val d = resources.displayMetrics.density
                p.style = Paint.Style.FILL; p.color = if (running) s.card else s.primary; g.drawCircle(r, r, r - d, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f * d; p.color = if (running) s.primary else s.card; g.drawCircle(r, r, r - 1.5f * d, p)
                p.style = Paint.Style.FILL; p.color = if (running) s.primary else s.onPrimary
                if (running) g.drawRoundRect(r - 7 * d, r - 7 * d, r + 7 * d, r + 7 * d, 2 * d, 2 * d, p)
                else g.drawPath(Path().apply { moveTo(r - 6 * d, r - 9 * d); lineTo(r + 10 * d, r); lineTo(r - 6 * d, r + 9 * d); close() }, p)
            }
        }
    }

    fun card(c: Context, st: State, a: Acts): View {
        val s = Skin.of(c); val d = c.resources.displayMetrics.density; fun dp(v: Int) = (v * d).toInt()
        fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(c).apply { text = t; textSize = size; setTextColor(color); if (bold) typeface = Typeface.create(Typeface.DEFAULT, 600, false) }
        fun act(t: String, go: () -> Unit) = text(t, 15f, s.primary, true).apply { gravity = Gravity.CENTER; minHeight = dp(44); setPadding(dp(10), 0, dp(10), 0); setOnClickListener { go() } }
        fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f, top: Int = 0) = LinearLayout.LayoutParams(w, h, weight).apply { topMargin = dp(top) }
        val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(8))
            background = GradientDrawable().apply { setColor(s.card); cornerRadius = 16 * d; setStroke(dp(1), s.outline) } }
        val head = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
        head.addView(text(if (st.list != null) "选一个插件" else st.title ?: "还没有插件", 17f, s.ink, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, lp(0, weight = 1f))
        head.addView(act("收起", a::fold)); head.addView(act("关闭", a::close)); box.addView(head, lp())
        val body = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        if (st.list != null) {
            for ((id, name) in st.list) body.addView(text(name, 15f, s.ink).apply { gravity = Gravity.CENTER_VERTICAL; minHeight = dp(48); setOnClickListener { a.pick(id) } }, lp())
            if (st.list.isEmpty()) body.addView(text("还没有写好的插件，先在 FDS 里写或导入。", 15f, s.ink), lp(top = 4))
        } else if (st.panel != null) body.addView(PluginPanel.view(c, st.panel), lp(top = 4))
        else if (st.lines.isEmpty()) body.addView(text(if (st.running) "正在运行" else "运行后会收成一个小圆钮：点一下停止或再运行，按住展开，可以拖动。", 13f, s.muted), lp())
        else for (l in st.lines) body.addView(text(l, 13f, s.ink).apply { typeface = Typeface.MONOSPACE; maxLines = 4; ellipsize = TextUtils.TruncateAt.END }, lp())
        box.addView(MaxHeightScrollView(c, if (st.list == null && st.panel != null) c.resources.displayMetrics.heightPixels / 2 else minOf(dp(200), c.resources.displayMetrics.heightPixels / 3)).apply { addView(body) }, lp(top = 2))
        if (st.list == null && st.title != null) box.addView(text(if (st.running) "停止" else "运行", 15f, if (st.running) s.ink else s.onPrimary, true).apply {
            gravity = Gravity.CENTER; background = GradientDrawable().apply { cornerRadius = 12 * d; if (st.running) setStroke(dp(1), s.outline) else setColor(s.primary) }; setOnClickListener { a.toggle() }
        }, lp(h = dp(48), top = 12))
        val foot = LinearLayout(c); foot.addView(act(if (st.list != null) "返回" else "换插件", a::choose), lp(0, weight = 1f)); foot.addView(act("打开 FDS", a::fds), lp(0, weight = 1f)); box.addView(foot, lp(top = 4))
        return box
    }
}
