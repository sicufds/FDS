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
 * 收起时是一个小圆钮：点一下展开，能看到正在跑的每一个、单独停止；拖动换位置，拖到屏幕下面的「拖到这里关闭」就关掉。
 * 只认用户的手指：智能体的点击到不了这里。它要启动插件，只能走 [PluginAi] 那条受「允许 AI 运行」限制的路。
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
    /** 点过一次「全部停止并关闭」，等用户确认。 */
    private var sure = false
    private val calm = Runnable { sure = false; drawn = null; draw() }
    /** 智能体启动插件时自己露出来的，用户没有点过：都跑完就自己收走。 */
    private var guest = false
    /** 上次看时正在跑的。 */
    private var was: Set<String> = emptySet()
    /** 拖圆钮时屏幕下面的「拖到这里关闭」，和拖之前圆钮在哪。 */
    private var bin: TextView? = null
    private var from: Pair<Int, Int>? = null
    private var drawn: Any? = null

    override fun onBind(i: Intent?): IBinder? = null
    override fun onCreate() { super.onCreate(); wm = getSystemService(WindowManager::class.java); now = this }

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        foreground()
        if (i?.action == CLOSE) { close(); return START_NOT_STICKY }
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY }
        val want = i?.getStringExtra(ID); val run = i?.getBooleanExtra(RUN, false) == true; was = PluginConsole.live.toSet()
        // 智能体启动的已经在跑了，只露出圆钮；浮窗已经开着就不动它
        if (i?.getBooleanExtra(SHOW, false) == true) { if (shell == null) { id = pick(this, want); open = false; choosing = false; guest = true }; draw(); ui.removeCallbacks(tick); ui.post(tick); return START_NOT_STICKY }
        // 浮窗已经开着、用户正在用别的插件：不抢过来，只让它开始
        if (run && want != null && shell != null && (open || PluginConsole.live.isNotEmpty())) launch(want)
        else { id = pick(this, want); open = !run; choosing = false; if (run) start() else draw() }
        ui.removeCallbacks(tick); ui.post(tick)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (now === this) now = null
        ui.removeCallbacksAndMessages(null); drop(shell); drop(label); drop(bin); shell = null; label = null; bin = null
        super.onDestroy()
    }

    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); hush(); drop(bin); bin = null; drawn = null; draw() }

    private val lanes get() = (application as FdsApp).runner.plugins
    /** 关掉浮窗时，正在跑的插件也停下，不留一个看不见的在跑。 */
    private fun close() { ui.removeCallbacks(calm)
        if (PluginConsole.live.size > 1 && !sure && Settings.canDrawOverlays(this)) { sure = true; open = true; choosing = false; drawn = null; draw(); ui.postDelayed(calm, 10_000); return }
        lanes.stopAll(); stopSelf() }

    private fun drop(v: View?) { if (v != null) try { wm.removeView(v) } catch (_: Exception) { } }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private val tick = object : Runnable {
        override fun run() {
            val on = PluginConsole.live.toSet(); val end = was - on; was = on
            if (!open) end.lastOrNull()?.let { x -> id = x; say((if (on.isEmpty() && end.size == 1) "" else (title(x) ?: "插件") + "：") + PluginConsole.of(x).outcome()) }
            // 手指正按着时不重画，不然一直有输出的插件点不到「停止」
            if (shell?.touching != true) draw()
            ui.postDelayed(this, 250)
        }
    }

    /** 状态没变就不重画。 */
    private fun draw() {
        val p = id?.let { Plugins.get(this, it) }
        val live = PluginConsole.live.toList(); val out = id?.let { PluginConsole.of(it) }; val running = out?.running == true; val face = out?.panel?.takeIf { running && it.now != null }; val panel = face?.now
        val state = PluginFloat.State(p?.manifest?.title, running, if (panel == null) out?.tail().orEmpty() else emptyList(), if (choosing) Plugins.all(this).filter { Plugins.code(this, it.id).isNotBlank() }.map { it.id to it.manifest.title } else null, panel, face, live.filter { it != id || choosing }.map { it to (title(it) ?: "插件") }, sure)
        val key = if (open) state else live.size; if (live.size < 2) sure = false; if (drawn == key && shell != null) return
        val moved = shell?.wide != open || drawn == null; drawn = key
        val s = shell ?: FloatShell(this, { x, y -> move(x, y) }).also { shell = it }
        s.wide = open; s.tap = if (open) null else ({ hush(); guest = false; open = true; draw() }); s.hold = s.tap; s.dropped = if (open) null else ::land
        s.show(if (open) PluginFloat.card(this, state, object : PluginFloat.Acts {
            override fun toggle() { val x = id; if (x != null && x in PluginConsole.live) lanes.stop(x) else start() }
            override fun stop(id: String) = lanes.stop(id)
            override fun choose() { choosing = !choosing; draw() }
            override fun pick(id: String) { this@PluginFloatService.id = id; remember(this@PluginFloatService, id); choosing = false; draw() }
            override fun fold() { open = false; draw() }
            override fun close() = this@PluginFloatService.close()
            override fun fds() { open = false; draw(); startActivity(Intent(this@PluginFloatService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }) else PluginFloat.dot(this, live.size))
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
        if (!open && from == null) { from = a.x to a.y; target() }
        a.x += dx; a.y += dy; keepInside(a); at = a.x to a.y; if (!open) lit(over(a))
        try { wm.updateViewLayout(s, a) } catch (_: Exception) { }
    }

    // ---- 拖到下面关闭 ----

    private fun target() {
        val s = Skin.of(this); val n = PluginConsole.live.size
        val v = TextView(this).apply { text = "拖至此处关闭" + (if (n > 1) "，$n 个插件将停止" else if (n == 1) "，插件将停止" else ""); textSize = 15f; gravity = Gravity.CENTER; setTextColor(s.ink); minHeight = dp(64); setPadding(dp(24), dp(12), dp(24), dp(12)) }
        val q = params(); q.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; q.width = dp(300); q.height = ViewGroup.LayoutParams.WRAP_CONTENT; q.y = dp(28)
        try { wm.addView(v, q); bin = v; lit(false) } catch (_: Exception) { }
    }
    private fun lit(on: Boolean) { val v = bin ?: return; if (v.tag == on) return; v.tag = on; val s = Skin.of(this)
        v.setTextColor(if (on) s.bg else s.ink); v.background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(if (on) s.blocked else s.card); setStroke(dp(1), if (on) s.blocked else s.outline) } }
    /** 圆钮的中心到了下面那一块。 */
    private fun over(a: WindowManager.LayoutParams): Boolean { val m = resources.displayMetrics; val r = dp(PluginFloat.DOT) / 2; return a.y + r > m.heightPixels - dp(120) && abs(a.x + r - m.widthPixels / 2) < dp(150) }
    /** 松手了。done：用户自己松开的，不是被系统打断。 */
    private fun land(done: Boolean) { val was = from ?: return; from = null; drop(bin); bin = null
        if (done && lp?.let(::over) == true) { at = was; close() } }

    /** 插件要显示界面：展开。 */
    private fun raise(want: String) { if (id != want) { id = want; remember(this, want) }; choosing = false; open = true; hush(); draw() }

    private fun title(id: String) = Plugins.get(this, id)?.manifest?.title

    private fun start() {
        val p = id?.let { Plugins.get(this, it) }; hush()
        if (p == null) { open = true; choosing = true; draw(); return }
        // 先收起来，不挡着下面的应用；等手指离开、前台回到那个应用再开始
        open = false; draw()
        launch(p.id)
    }
    private fun launch(id: String) { ui.postDelayed({ if (now === this) Plugins.get(this, id)?.let { p -> PluginFloat.run(this, p, Plugins.code(this, id))?.let { if (open) hint(it) else say(it) } } }, 300) }
    private fun hint(text: String) { android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_LONG).show() }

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
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play).setContentTitle("插件浮窗已打开").setContentText("点击圆钮展开，拖至屏幕底部关闭").setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止全部插件并关闭", off).build()).build()
        if (android.os.Build.VERSION.SDK_INT >= 34) startForeground(NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(NOTE, n)
    }

    /** 测试用：现在在屏幕上的位置。 */
    internal fun bounds(): android.graphics.Rect? = shell?.takeIf { it.isLaidOut }?.let { v -> val p = IntArray(2); v.getLocationOnScreen(p); android.graphics.Rect(p[0], p[1], p[0] + v.width, p[1] + v.height) }
    internal val folded get() = !open
    internal fun root(): View? = shell

    companion object {
        private const val CHANNEL = "plugin_float"; private const val NOTE = 7297
        private const val CLOSE = "app.fds.FLOAT_CLOSE"; private const val ID = "id"; private const val RUN = "run"; private const val SHOW = "show"; private const val LAST = "plugin_float"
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
        /** 智能体启动了一个插件：露出圆钮，用户看得见、停得掉。没有悬浮窗权限时，在行动页里停。 */
        fun show(c: Context, id: String) { if (Settings.canDrawOverlays(c)) try { c.startForegroundService(Intent(c, PluginFloatService::class.java).putExtra(ID, id).putExtra(SHOW, true)) } catch (_: Exception) { } }
        /** 行动页点一下：收成圆钮运行，FDS 退到后面。返回要告诉用户的话。 */
        fun go(c: Context, id: String): String? = if (!Settings.canDrawOverlays(c)) open(c, id) else if (!auto(c, id)) "打开失败，请重试。" else { back(c); null }
        private fun back(c: Context) { var x: Context? = c; while (x is ContextWrapper && x !is Activity) x = x.baseContext; (x as? Activity)?.moveTaskToBack(true) }
        /** 智能体启动的跑完了，圆钮留几秒让用户看到结果，再收走。 */
        fun leave() { Handler(Looper.getMainLooper()).postDelayed({ now?.let { if (it.guest && !it.open && PluginConsole.live.isEmpty()) it.stopSelf() } }, 6_000) }
        fun dismiss() { now?.stopSelf() }

        /** 打开浮窗并让 FDS 退到后面。返回要告诉用户的话；空表示已经打开。 */
        fun open(c: Context, id: String?): String? {
            if (!Settings.canDrawOverlays(c)) return try {
                c.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + c.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "请先允许 FDS「显示在其他应用上层」，返回后重新点击「浮窗」。"
            } catch (_: Exception) { "请在系统的应用信息中允许 FDS「显示在其他应用上层」。" }
            return try {
                c.startForegroundService(Intent(c, PluginFloatService::class.java).putExtra(ID, id))
                back(c); null
            } catch (_: Exception) { "浮窗打开失败，请重试。" }
        }
    }
}

/** 浮窗的外壳：拖动、点一下、按住。不是用户手指发出的触摸一律不理。 */
internal class FloatShell(c: Context, private val move: (Int, Int) -> Unit) : FrameLayout(c) {
    var wide = true
    var tap: (() -> Unit)? = null
    var hold: (() -> Unit)? = null
    /** 拖完松手。true = 用户自己松开的。 */
    var dropped: ((Boolean) -> Unit)? = null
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
            MotionEvent.ACTION_UP -> { removeCallbacks(press); if (dragging) dropped?.invoke(true) else if (!held) tap?.invoke() }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(press); dropped?.invoke(false) }
        }
        return true
    }
}

internal object PluginFloat {
    const val DOT = 48
    data class State(val title: String?, val running: Boolean, val lines: List<String>, val list: List<Pair<String, String>>?, /** 插件自己的界面。 */ val panel: List<PluginPanel.Item>? = null, val face: PluginPanel? = null, /** 另外还在跑的。 */ val others: List<Pair<String, String>> = emptyList(), /** 等用户确认全部停止。 */ val sure: Boolean = false)
    interface Acts { fun toggle(); fun stop(id: String); fun choose(); fun pick(id: String); fun fold(); fun close(); fun fds() }

    /** 无障碍服务发出的触摸带有 0x800 标记，设备号是 0。 */
    fun byHand(flags: Int, device: Int) = flags and 0x800 == 0 && device != 0

    /** 插件页、行动页、浮窗和智能体用同一个入口。by：哪个智能体启动的，空 = 用户。返回没能开始的原因；空表示已经开始，结束或没能开始时都会调用 ended。 */
    fun run(c: Context, p: Plugins.Plugin, code: String, by: PluginAi.Start? = null, ended: () -> Unit = {}): String? {
        val app = c.applicationContext as FdsApp
        app.runner.plugins.why(p.id)?.let { return it }
        if (code.isBlank()) return "该插件没有代码。"
        if (PluginPermission.MODEL in p.manifest.permissions && !OptionalPackage.MODEL.ready(c)) return "需要「${ModelRunner.NAME}」，请先在 FDS 插件页下载。"
        val out = PluginConsole.of(p.id); out.begin(); if (by == null) PluginAi.forget(p.id); var last = ""
        if (app.runner.startPlugin(PluginRun(p, code, by?.call), by) { last = it; ended() }) { PluginUse.note(c, p.id); return null }
        out.refuse(last); return last
    }

    /** 没有在跑：三角；在跑：写着有几个。 */
    fun dot(c: Context, count: Int): View {
        val s = Skin.of(c); val running = count > 0
        return object : View(c) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(g: Canvas) {
                val r = width / 2f; val d = resources.displayMetrics.density
                p.style = Paint.Style.FILL; p.color = if (running) s.card else s.primary; g.drawCircle(r, r, r - d, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f * d; p.color = if (running) s.primary else s.card; g.drawCircle(r, r, r - 1.5f * d, p)
                p.style = Paint.Style.FILL; p.color = if (running) s.primary else s.onPrimary
                if (running) { p.textSize = 18 * d; p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.create(Typeface.DEFAULT, 600, false); g.drawText(count.toString(), r, r - (p.ascent() + p.descent()) / 2, p) }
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
        head.addView(text(if (st.list != null) "选择插件" else st.title ?: "暂无插件", 17f, s.ink, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, lp(0, weight = 1f))
        head.addView(act("收起", a::fold)); val on = st.others.size + if (st.running) 1 else 0; head.addView(act(if (st.sure) "确认停止 $on 个插件" else if (on > 1) "全部停止并关闭" else if (on == 1) "停止并关闭" else "关闭", a::close)); box.addView(head, lp())
        val body = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        if (st.list != null) {
            for ((id, name) in st.list) body.addView(text(name, 15f, s.ink).apply { gravity = Gravity.CENTER_VERTICAL; minHeight = dp(48); setOnClickListener { a.pick(id) } }, lp())
            if (st.list.isEmpty()) body.addView(text("没有可运行的插件，请先在 FDS 中编写或导入。", 15f, s.ink), lp(top = 4))
        } else if (st.panel != null) body.addView(st.face!!.view(c, st.panel), lp(top = 4))
        else if (st.lines.isEmpty()) body.addView(text(if (st.running) "正在运行" else "运行后收为圆钮：点击展开，拖动移位，拖至屏幕底部关闭。", 13f, s.muted), lp())
        else for (l in st.lines) body.addView(text(l, 13f, s.ink).apply { typeface = Typeface.MONOSPACE; maxLines = 4; ellipsize = TextUtils.TruncateAt.END }, lp())
        box.addView(MaxHeightScrollView(c, if (st.list == null && st.panel != null) c.resources.displayMetrics.heightPixels / 2 else minOf(dp(200), c.resources.displayMetrics.heightPixels / 3)).apply { addView(body) }, lp(top = 2))
        if (st.list == null && st.title != null) box.addView(text(if (st.running) "停止" else "运行", 15f, if (st.running) s.ink else s.onPrimary, true).apply {
            gravity = Gravity.CENTER; background = GradientDrawable().apply { cornerRadius = 12 * d; if (st.running) setStroke(dp(1), s.outline) else setColor(s.primary) }; setOnClickListener { a.toggle() }
        }, lp(h = dp(48), top = 12))
        // 另外还在跑的，点名字换过去，也可以单独停
        if (st.others.isNotEmpty()) { box.addView(text(if (st.list != null) "正在运行" else "其他正在运行的", 13f, s.muted), lp(top = 12))
            for ((id, name) in st.others) { val row = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
                row.addView(text(name, 15f, s.ink).apply { gravity = Gravity.CENTER_VERTICAL; minHeight = dp(44); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setOnClickListener { a.pick(id) } }, lp(0, weight = 1f)); row.addView(act("停止") { a.stop(id) }); box.addView(row, lp()) } }
        val foot = LinearLayout(c); foot.addView(act(if (st.list != null) "返回" else "切换插件", a::choose), lp(0, weight = 1f)); foot.addView(act("打开 FDS", a::fds), lp(0, weight = 1f)); box.addView(foot, lp(top = 4))
        return box
    }
}
