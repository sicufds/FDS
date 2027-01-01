package app.fds.tools.screen

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Notification
import app.fds.update.confirmationGate
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.graphics.Path
import android.graphics.Rect
import kotlin.random.Random
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The accessibility service the user switches on in system settings.
 * It does nothing by itself: it only lets tools read the screen when a task asks for it.
 * It never stores or sends anything.
 */
class FdsAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        try {
            val info = serviceInfo
            info.flags = info.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            serviceInfo = info
        } catch (_: Exception) { /* No window evidence means potentially visible. */ }
        app.fds.BridgeForeground.invalidateAll()
        instance = this
        TouchShield.releaseForUser(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Only the name of the app that came to the front is used (for Lumi's reactions); no screen content is read.
        // 这里出错会让整个 FDS 退出，系统随后就把服务标成“出现故障”，所以什么错都不往外抛
        try {
            // 智能体自己的屏幕上换了窗口，和用户的屏幕无关
            if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && app.fds.side.SideScreen.any)
                when (val at = app.fds.side.SideScreen.displayOf(this, event.windowId)) { 0 -> { }; null -> app.fds.BridgeForeground.invalidateAll(); else -> { app.fds.BridgeForeground.changed(at, event.packageName?.toString().orEmpty()); return } }
            if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
                app.fds.SocialAccounts.onWindow(packageName, event?.packageName?.toString().orEmpty())
            if (event?.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) { HandWatch.onScroll(); return }
            val pkg = event?.packageName?.toString() ?: return
            if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
                // 只要一闪而过的提示（toast，比如“发送成功”“网络错误”），通知栏里的通知不看
                if (event.parcelableData !is Notification && !ScreenPrivacy.isReadProtected(pkg)) {
                    val t = event.text.joinToString(" ").trim()
                    if (t.isNotEmpty()) onToast(t)
                }
                return
            }
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) app.fds.ForegroundApp.seen(pkg)
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) app.fds.plugin.PluginAuto.changed(this) { rootInActiveWindow?.packageName?.toString() }
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                getSharedPreferences("fds_prefs", MODE_PRIVATE).getBoolean("app_react", false)
            ) {
                app.fds.AppWatcher.onWindow(this, pkg)
            }
        } catch (e: Throwable) { }
    }

    /** 智能体有自己的屏幕时，「当前窗口」指它正在用的那一块。 */
    override fun getRootInActiveWindow(): AccessibilityNodeInfo? = if (app.fds.side.SideScreen.any || app.fds.side.SideScreen.display != 0) app.fds.side.SideScreen.root(this) else super.getRootInActiveWindow()
    override fun getWindows(): List<android.view.accessibility.AccessibilityWindowInfo> = if (app.fds.side.SideScreen.display != 0) app.fds.side.SideScreen.windows(this) else super.getWindows()

    override fun onInterrupt() { app.fds.BridgeForeground.invalidateAll(); TouchShield.releaseForUser(this) }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) { app.fds.BridgeForeground.invalidateAll(); TouchShield.releaseForUser(this); instance = null }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) { app.fds.BridgeForeground.invalidateAll(); TouchShield.releaseForUser(this); instance = null }
        super.onDestroy()
    }

    /** 最近一次点击的位置和时间（都是用户批准过的点击）。screen.type_text 找不到输入框时，靠它在原位粘贴。 */
    @Volatile var lastTapX = -1
    @Volatile var lastTapY = -1
    @Volatile var lastTapAt = 0L

    /**
     * Taps a point on the screen like a finger would. Blocks (up to 2 s): call from a background thread.
     * Used when an element does not offer a normal "click" action.
     */
    fun tapAt(x: Int, y: Int, durationMs: Long = 60, quick: Boolean = false): Boolean {
        lastTapX = x
        lastTapY = y
        // 用户的手碰了屏幕，系统会取消这一下，应用收不到点击：等手离开、画面没变，再点一次。长按可能已经生效，不重来
        for (round in 0..1) {
            lastTapAt = System.currentTimeMillis()
            val path = Path()
            path.moveTo(x.toFloat(), y.toFloat())
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
                .build()
            val latch = CountDownLatch(1)
            val completed = AtomicBoolean(false)
            val cancelled = AtomicBoolean(false)
            val accepted = dispatchGuarded(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        completed.set(true)
                        latch.countDown()
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        cancelled.set(true)
                        latch.countDown()
                    }
                },
                null, wait = !quick
            )
            if (!accepted) return false
            latch.await(2, TimeUnit.SECONDS)
            if (completed.get()) return true
            if (!cancelled.get() || quick || durationMs > 300) return false
        }
        return false
    }

    /** True when taps and swipes should look like a real finger (small random offsets, uneven speed). */
    fun humanTouch(): Boolean = getSharedPreferences("fds_prefs", MODE_PRIVATE).getBoolean("human_touch", true)

    /** 每一笔的起点。整笔手势都交给起点处的窗口。 */
    private fun starts(g: GestureDescription): List<Pair<Int, Int>> = (0 until g.strokeCount).map { i ->
        val at = FloatArray(2)
        // 单点没有长度，补一小段才量得出位置
        val p = Path(g.getStroke(i).path).apply { rLineTo(1f, 1f) }
        android.graphics.PathMeasure(p, false).getPosTan(0f, at, null)
        at[0].toInt() to at[1].toInt()
    }

    /** wait：用户的手在屏幕上时先等它离开。要求最快的那几种不等，直接返回没点成。 */
    private fun dispatchGuarded(gesture: GestureDescription, callback: GestureResultCallback,
                                handler: android.os.Handler?, wait: Boolean = true): Boolean {
        // 在自己的屏幕上：和用户的手、插件按住的手指都不相干
        if (app.fds.side.SideScreen.display != 0) return dispatchChecked(gesture, callback, handler, false)
        if (app.fds.launcher.TouchLink.wanted) { } else if (wait) HandWatch.handsOff(this) else HandWatch.arm(this)
        // 说好了和用户一起操作：和用户的手合在一条触摸流里发，不走系统的手势通道，否则两边会互相取消
        val together = try { app.fds.launcher.TouchLink.ready() } catch (_: HeldFingers.Lost) { return false }
        if (together) { HeldFingers.letGo("插件再次点击或滑动了屏幕"); return blend(gesture, callback) }
        // 按住的手指和新的手势不能同时在屏幕上
        HeldFingers.letGo("插件再次点击或滑动了屏幕")
        return dispatchChecked(gesture, callback, handler, true)
    }

    private fun blend(g: GestureDescription, callback: GestureResultCallback): Boolean {
        if (app.fds.core.kernel.SelfGuard.active() || !app.fds.CageRuntime.touchAllowed()) return false
        app.fds.CageRuntime.covered(this, starts(g))?.let { throw app.fds.core.tool.ToolException(app.fds.core.tool.ErrorCodes.TARGET_NOT_ALLOWED, "没有点下去：$it。先重新看屏幕再决定。") }
        val ticket = confirmationGate.beginInput() ?: return false
        return app.fds.launcher.TouchLink.play(g) { ok -> confirmationGate.endInput(ticket); if (ok) callback.onCompleted(g) else callback.onCancelled(g) }.also { if (!it) confirmationGate.endInput(ticket) }
    }

    /** 按住不放的手指走的每一段：同样的检查，只是「屏蔽触摸」的放行由 [HeldFingers] 从按下管到松开。 */
    internal fun dispatchHeld(gesture: GestureDescription, callback: GestureResultCallback, handler: android.os.Handler, sight: app.fds.CageRuntime.Sight): Boolean = dispatchChecked(gesture, callback, handler, false, sight)

    /** 手势要写明落在哪块屏幕上。 */
    private fun here(g: GestureDescription): GestureDescription { val id = app.fds.side.SideScreen.display; if (id == 0 || android.os.Build.VERSION.SDK_INT < 30) return g
        return GestureDescription.Builder().setDisplayId(id).also { b -> for (i in 0 until g.strokeCount) b.addStroke(g.getStroke(i)) }.build() }

    /** 几根手指同时、或者一下接一下地点。准确点在给的位置。 */
    internal fun tapMany(points: List<Pair<Int, Int>>, times: Int, ms: Long, gap: Long): Boolean {
        val b = GestureDescription.Builder()
        for (i in 0 until times) for ((x, y) in points) b.addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x.toFloat(), y.toFloat()) }, i * (ms + gap), ms))
        val done = CountDownLatch(1); val ok = AtomicBoolean(false)
        if (!dispatchGuarded(b.build(), object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) { ok.set(true); done.countDown() }
                override fun onCancelled(g: GestureDescription?) { done.countDown() }
            }, null, wait = false)) return false
        done.await(times * (ms + gap) + 1_500, TimeUnit.MILLISECONDS); return ok.get()
    }

    private fun dispatchChecked(gesture: GestureDescription, callback: GestureResultCallback, handler: android.os.Handler?, shield: Boolean, sight: app.fds.CageRuntime.Sight? = null): Boolean {
        if (app.fds.core.kernel.SelfGuard.active() || sight?.fresh != true && !app.fds.CageRuntime.touchAllowed()) return false
        // 前台应用没变，也可能有别的窗口刚好盖在落点上
        starts(gesture).let { p -> if (sight?.fresh == true) sight.covered(p) else app.fds.CageRuntime.covered(this, p) }?.let {
            throw app.fds.core.tool.ToolException(app.fds.core.tool.ErrorCodes.TARGET_NOT_ALLOWED, "没有点下去：$it。先重新看屏幕再决定。") }
        val side = app.fds.side.SideScreen.display
        if (side == 0) StuckFingers.settle()
        val count = StuckFingers.together(gesture); val ids = HeldFingers.ids()
        val ticket = confirmationGate.beginInput() ?: return false
        var accepted = false
        // 屏蔽人手触摸开着时，FDS 自己的手势临时放行
        try {
            if (shield && !TouchShield.beginPass(this, ticket)) return false
            accepted = dispatchGesture(here(gesture), object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) {
                    if (shield) TouchShield.endPass(this@FdsAccessibilityService, ticket)
                    confirmationGate.endInput(ticket)
                    callback.onCompleted(g)
                }
                override fun onCancelled(g: GestureDescription?) {
                    if (side == 0) { HandWatch.interrupted(); StuckFingers.cancelled(this@FdsAccessibilityService, count, ids) }
                    if (shield) TouchShield.endPass(this@FdsAccessibilityService, ticket)
                    confirmationGate.endInput(ticket)
                    callback.onCancelled(g)
                }
            }, handler)
            return accepted
        } finally {
            if (!accepted) { if (shield) TouchShield.endPass(this, ticket); confirmationGate.endInput(ticket) }
        }
    }

    /** Random number around 0 (mostly small, sometimes larger), between -1 and 1. */
    private fun wobble(): Float = ((Random.nextFloat() + Random.nextFloat() + Random.nextFloat()) / 3f - 0.5f) * 2f

    /** Taps somewhere inside the element, not always its exact middle, with a slightly different press time. */
    fun humanTap(bounds: Rect): Boolean {
        val x = bounds.exactCenterX() + wobble() * bounds.width() * 0.22f
        val y = bounds.exactCenterY() + wobble() * bounds.height() * 0.22f
        return tapAt(
            x.toInt().coerceIn(bounds.left + 1, maxOf(bounds.left + 1, bounds.right - 1)),
            y.toInt().coerceIn(bounds.top + 1, maxOf(bounds.top + 1, bounds.bottom - 1)),
            Random.nextLong(45, 115)
        )
    }

    /** A tap at a screen point with a few pixels of error. */
    fun nudged(v: Int): Int = if (humanTouch()) v + (wobble() * 6f).toInt() else v

    /**
     * Swipes inside the area like a finger: a slightly curved path, start and end points that differ a little every time,
     * and a different speed each time. down = the page moves up (read further down). Blocks up to 2 s.
     */
    fun humanSwipe(area: Rect, down: Boolean): Boolean {
        val w = area.width().toFloat()
        val h = area.height().toFloat()
        val near = 0.72f + wobble() * 0.04f
        val far = 0.28f + wobble() * 0.04f
        val sx = area.left + w * (0.5f + wobble() * 0.12f)
        val sy = area.top + h * (if (down) near else far)
        val ex = sx + w * wobble() * 0.05f
        val ey = area.top + h * (if (down) far else near)
        val path = Path()
        path.moveTo(sx, sy)
        path.quadTo((sx + ex) / 2f + w * wobble() * 0.06f, (sy + ey) / 2f, ex, ey)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, Random.nextLong(260, 520)))
            .build()
        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        val accepted = dispatchGuarded(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    completed.set(true)
                    latch.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    latch.countDown()
                }
            },
            null
        )
        if (!accepted) return false
        latch.await(2, TimeUnit.SECONDS)
        return completed.get()
    }

    /** Swipes from one point to another (used to replay a recorded swipe). Blocks up to 3 s. */
    /** exact：不加随机偏移，准确从起点到终点。 */
    fun swipeBetween(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long, exact: Boolean = false): Boolean {
        val j = if (humanTouch() && !exact) 4f else 0f
        val path = Path()
        path.moveTo(x1 + wobble() * j, y1 + wobble() * j)
        path.lineTo(x2 + wobble() * j, y2 + wobble() * j)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(20, 1500)))
            .build()
        val latch = CountDownLatch(1)
        val completed = AtomicBoolean(false)
        val accepted = dispatchGuarded(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) { completed.set(true); latch.countDown() }
                override fun onCancelled(gestureDescription: GestureDescription?) { latch.countDown() }
            },
            null, wait = !exact
        )
        if (!accepted) return false
        latch.await(3, TimeUnit.SECONDS)
        return completed.get()
    }

    companion object {
        @Volatile
        var instance: FdsAccessibilityService? = null

        /** 最近几条 toast（时间, 文字）。动作之后的反馈里会带上，AI 就能看到“发送成功”“网络错误”这类一闪而过的提示。 */
        private val toasts = ArrayDeque<Pair<Long, String>>()

        fun onToast(text: String) {
            synchronized(toasts) {
                toasts.addLast(System.currentTimeMillis() to text.take(80))
                while (toasts.size > 6) toasts.removeFirst()
            }
        }

        fun toastsSince(t: Long): List<String> = synchronized(toasts) { toasts.filter { it.first >= t }.map { it.second } }

        /** The interactive elements found by the last screen.read, numbered 0..n. Used by screen.tap(element). */
        var snapshot: List<AccessibilityNodeInfo>
            get() = app.fds.side.SideScreen.current()?.nodes ?: shared
            set(v) { val s = app.fds.side.SideScreen.current(); if (s == null) shared = v else s.nodes = v }
        @Volatile private var shared: List<AccessibilityNodeInfo> = emptyList()
    }
}

/**
 * 无障碍服务的真实状态。手机设置里 FDS 的开关开着、服务却没连上，就是系统写的“此服务出现故障”：
 * FDS 上次意外退出、或被手机省电清理掉以后，系统不会自己重连，要在设置里把开关关掉再打开。
 */
object A11yHealth {
    const val OK = "ok"
    const val BROKEN = "broken"
    const val OFF = "off"

    /** 给 AI（和 Claude 连接）看的说明：它就能告诉用户该怎么修，而不是说“没开”。 */
    const val BROKEN_HINT = "FDS 无障碍服务异常：手机设置中的开关仍为开启，但服务已停止（系统显示“此服务出现故障”）。" +
        "请告诉用户：到 设置 → 无障碍 → FDS，把开关关闭再打开（FDS 行动页最上面也有按钮）。修好之前不要重试读屏和点击。"

    /** enabled_accessibility_services（冒号分隔的组件名）里有没有 FDS。纯文字判断，方便测试。 */
    fun listed(setting: String?, pkg: String, cls: String): Boolean {
        if (setting.isNullOrBlank()) return false
        val full = "$pkg/$cls"
        val short = if (cls.startsWith("$pkg.")) pkg + "/" + cls.removePrefix(pkg) else full
        return setting.split(':').any { val s = it.trim(); s.equals(full, true) || s.equals(short, true) }
    }

    private val cls: String get() = FdsAccessibilityService::class.java.name

    fun state(ctx: Context): String {
        if (FdsAccessibilityService.instance != null) return OK
        val s = try { Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) } catch (e: Exception) { null }
        return if (listed(s, ctx.packageName, cls)) BROKEN else OFF
    }

    /**
     * 用电脑 adb 授权过 WRITE_SECURE_SETTINGS 的手机，FDS 能自己把开关关了再开。
     * 会等将近 1 秒，别在主线程调。发出了返回 true（不保证系统一定重连）。
     */
    fun repair(ctx: Context): Boolean {
        if (ctx.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != PackageManager.PERMISSION_GRANTED) return false
        return try {
            val cr = ctx.contentResolver
            val key = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            val others = (Settings.Secure.getString(cr, key) ?: "").split(':').filter { it.isNotBlank() && !listed(it, ctx.packageName, cls) }
            Settings.Secure.putString(cr, key, others.joinToString(":"))
            Thread.sleep(800)
            Settings.Secure.putString(cr, key, (others + (ctx.packageName + "/" + cls)).joinToString(":"))
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            true
        } catch (e: Exception) { false }
    }

    /** 直接打开 FDS 自己的无障碍页面（一眼能看到那个开关）；手机不支持就打开无障碍总列表。 */
    fun openSettings(ctx: Context): Boolean {
        val detail = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
            .putExtra(Intent.EXTRA_COMPONENT_NAME, ctx.packageName + "/" + cls)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { ctx.startActivity(detail); return true } catch (e: Exception) { }
        try { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true } catch (e: Exception) { }
        return false
    }

    /**
     * FDS 在后台被拉起来时（开机、定时任务、Claude 连接）查一次：坏了就先试着自己修，修不了发个通知。
     * 6 小时内只提醒一次，免得烦。
     */
    fun checkInBackground(ctx: Context) {
        if (state(ctx) != BROKEN) return
        if (repair(ctx)) {
            Thread.sleep(2000)
            if (state(ctx) != BROKEN) return
        }
        val p = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - p.getLong("a11y_warn_at", 0L) < 6 * 3600_000L) return
        p.edit().putLong("a11y_warn_at", now).apply()
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "读屏服务故障", NotificationManager.IMPORTANCE_DEFAULT))
            val open = Intent(ctx, app.fds.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val tap = PendingIntent.getActivity(ctx, 41, open, PendingIntent.FLAG_IMMUTABLE)
            nm.notify(4100, Notification.Builder(ctx, CHANNEL)
                .setContentTitle("FDS 读屏服务已停止")
                .setContentText("AI 现在无法读取屏幕。点击此处，按提示把无障碍中的 FDS 关闭再打开")
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build())
        } catch (e: Exception) { }
    }

    private const val CHANNEL = "fds_a11y"
}
