package app.fds.side

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import app.fds.BridgeForeground
import app.fds.launcher.BuiltInShell
import app.fds.tools.screen.FdsAccessibilityService
import java.util.concurrent.ConcurrentHashMap

/**
 * 智能体自己的屏幕：看、点、打开应用都在那里，用户的屏幕和手不受影响。
 * 谁有自己的屏幕，由 Core 按主体决定，挂在执行线程上；工具照常写「当前屏幕」，不知道区别。权限判断一条不少，看的是那块屏幕上的应用。
 * 屏幕没了不能悄悄换回用户的屏幕：先拒绝一次、说清楚，智能体再决定怎么做。
 */
object SideScreen {
    class Side internal constructor(val id: Int, val subject: String, val name: String, val metrics: DisplayMetrics) {
        @Volatile internal var used = System.currentTimeMillis()
        /** 编号只在自己的屏幕上有效，两块屏幕不能串。 */
        @Volatile internal var nodes: List<AccessibilityNodeInfo> = emptyList()
        @Volatile internal var items: List<app.fds.tools.screen.OcrItem> = emptyList()
    }
    private val sides = ConcurrentHashMap<String, Side>()
    /** 屏幕被关掉、而智能体还不知道的。 */
    private val gone = ConcurrentHashMap<String, String>()
    private val here = ThreadLocal<Side>()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private lateinit var ctx: Context
    private const val IDLE = 10 * 60_000L
    private const val CHANNEL = "fds_side"
    private const val NOTE = 4300

    val any: Boolean get() = sides.isNotEmpty()
    fun current(): Side? = here.get()
    /** 正在用哪块屏幕。0 = 用户的屏幕。 */
    val display: Int get() = here.get()?.id ?: 0
    fun list(): List<Side> = sides.values.toList()
    fun of(subject: String): Side? = sides[subject]

    fun <T> within(subject: String?, block: () -> T): T = on(subject?.let { sides[it] }, block)
    /** 换线程时带上提交那一刻的屏幕：中途关了也不会落到用户的屏幕上。 */
    fun <T> on(now: Side?, block: () -> T): T {
        val old = here.get()
        if (now == null) here.remove() else { now.used = System.currentTimeMillis(); here.set(now) }
        return try { block() } finally { if (old == null) here.remove() else here.set(old) }
    }

    /** 开不了时抛出，message 给用户看。已经有了就返回原来的。 */
    @Synchronized fun open(c: Context, subject: String, name: String): Side {
        ctx = c.applicationContext; check(ctx, subject)
        sides[subject]?.let { return it }
        if (sides.size >= 2) throw java.io.IOException("独立屏幕已有两块，请先关闭一块")
        val m = DisplayMetrics(); @Suppress("DEPRECATION") ctx.getSystemService(android.view.WindowManager::class.java).defaultDisplay.getRealMetrics(m)
        val w = minOf(m.widthPixels, m.heightPixels); val h = maxOf(m.widthPixels, m.heightPixels); m.widthPixels = w; m.heightPixels = h
        val id = BuiltInShell.openScreen(w, h, m.densityDpi)
        gone.remove(subject); return Side(id, subject, name, m).also { sides[subject] = it; note(); main.removeCallbacks(tick); main.postDelayed(tick, 60_000) }
    }

    /** why 不为空：不是智能体自己关的，下一步要告诉它。 */
    @Synchronized fun close(subject: String, why: String? = null) {
        val s = sides.remove(subject) ?: return
        if (why != null) gone[subject] = why
        try { BuiltInShell.closeScreen(s.id) } catch (_: Exception) { }
        note()
    }
    /** 用户按了停止。 */
    fun closeAll(why: String, only: (Side) -> Boolean = { true }) { if (any) Thread({ list().filter(only).forEach { close(it.subject, why) } }, "fds-side-close").start() }

    /** 屏幕还在不在。高级权限服务停了，系统会把屏幕一起收走。 */
    private fun check(c: Context, subject: String) { val s = sides[subject] ?: return
        if (!BuiltInShell.ready() || c.getSystemService(DisplayManager::class.java).getDisplay(s.id) == null) { sides.remove(subject); gone[subject] = "高级权限服务已停止，AI 的独立屏幕已关闭"; note() } }

    /** 要动屏幕之前问一次。返回说明 = 屏幕已经没了，这一步不能做；只说一次。 */
    fun lost(c: Context, subject: String, tool: String): String? {
        if (!any && gone.isEmpty() || !onScreen(tool)) return null
        check(c, subject)
        // 这一步提交时屏幕还在、中途没了：先不算说过，等它下一次再来时说
        return (if (current() != null) gone[subject] else gone.remove(subject))?.let { "$it。本步骤未执行。如需继续使用独立屏幕，请用 display.own 重新打开；直接重试将操作用户的屏幕。" }
    }
    internal fun onScreen(tool: String) = tool.startsWith("screen.") && tool != "screen.wait" || tool in setOf("device.open_app", "device.open_url", "device.open_link", "user.help", "plan.run", "code.phone")
    /** 要用主屏幕、或者自己来回切应用的，不能在单独的屏幕上做。 */
    internal val MAIN_ONLY = setOf("ai_app.ask", "social.open", "social.post", "social.reply", "social.inbox", "dev.ship")
    fun unfit(tool: String): String? = if (current() != null && tool in MAIN_ONLY) "该工具只能在用户的屏幕上使用。请先用 display.own 关闭独立屏幕。" else null

    // ---- 看 ----

    private fun windows(s: FdsAccessibilityService, id: Int): List<AccessibilityWindowInfo> = if (Build.VERSION.SDK_INT < 30) emptyList() else s.windowsOnAllDisplays.get(id).orEmpty()
    internal fun windows(s: FdsAccessibilityService) = windows(s, display)
    /** 有两块屏幕时，系统说的「当前窗口」可能在另一块上，所以自己从这一块里挑。 */
    internal fun root(s: FdsAccessibilityService): AccessibilityNodeInfo? {
        val all = windows(s)
        val w = all.firstOrNull { it.isActive } ?: all.firstOrNull { it.isFocused && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            ?: all.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.maxByOrNull { it.layer }
        return w?.root
    }
    /** 这个窗口在哪块屏幕上。空 = 找不到了。 */
    internal fun displayOf(s: FdsAccessibilityService, window: Int): Int? { if (Build.VERSION.SDK_INT < 30) return 0
        val all = s.windowsOnAllDisplays; for (i in 0 until all.size()) if (all.valueAt(i).any { it.id == window }) return all.keyAt(i); return null }
    fun metrics(s: Context): DisplayMetrics = here.get()?.metrics ?: s.resources.displayMetrics
    fun realMetrics(s: Context): DisplayMetrics = here.get()?.metrics ?: DisplayMetrics().also { @Suppress("DEPRECATION") requireNotNull(s.getSystemService(android.view.WindowManager::class.java)).defaultDisplay.getRealMetrics(it) }

    internal fun shot(side: Side): android.graphics.Bitmap? = try { BuiltInShell.frame(side.id, 92)?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) } } catch (_: Exception) { null }

    // ---- 做 ----

    /** 用户正开着的应用不能抢过来：系统会把它从用户眼前整个搬走。 */
    internal fun userHas(pkg: String): Boolean = FdsAccessibilityService.instance?.let { s -> windows(s, 0).any { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.root?.packageName?.toString() == pkg } } == true

    internal fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
    /** 只搬得动这几样。带附加内容的不搬，返回空。 */
    internal fun command(id: Int, i: Intent): String? {
        if (i.extras?.isEmpty == false) return null
        val at = i.component; val main = i.action == Intent.ACTION_MAIN
        if (at == null && (i.action != Intent.ACTION_VIEW || i.data == null)) return null
        return "am start --display $id -f 0x10000000" + (i.action?.let { " -a " + quote(it) } ?: "") + (if (main) " -c android.intent.category.LAUNCHER" else "") +
            (i.dataString?.let { " -d " + quote(it) } ?: "") + (if (at != null) " -n " + quote(at.flattenToString()) else i.`package`?.let { " -p " + quote(it) } ?: "")
    }

    /** 在自己的屏幕上打开。返回 false：现在用的是用户的屏幕，按原来的办法开。不能开时抛出。 */
    internal fun launch(c: Context, i: Intent): Boolean {
        val side = here.get() ?: return false
        val pkg = i.component?.packageName ?: i.`package` ?: try { c.packageManager.resolveActivity(i, 0)?.activityInfo?.packageName?.takeIf { it != "android" } } catch (_: Exception) { null }
        if (pkg == c.packageName) no("FDS 不能在独立屏幕上打开")
        if (pkg != null && userHas(pkg)) no("用户正在使用「${app.fds.CageRuntime.appName(c, pkg)}」，不能移至独立屏幕。请先处理其他步骤，或关闭独立屏幕并与用户沟通")
        val cmd = command(side.id, i) ?: no("本步骤只能在用户的屏幕上打开，独立屏幕不支持")
        val (code, out) = try { app.fds.tools.shizuku.ShizukuShell.run(cmd) } catch (e: Exception) { no(e.message ?: "高级权限未能执行") }
        if (code != 0 || "Error" in out || "Exception" in out) no("未能在独立屏幕上打开：" + out.takeLast(200))
        BridgeForeground.invalidate(); return true
    }
    internal fun back(): Boolean = here.get()?.let { s -> try { app.fds.tools.shizuku.ShizukuShell.run("input -d ${s.id} keyevent 4").first == 0 } catch (_: Exception) { false } } ?: false
    private fun no(why: String): Nothing = throw app.fds.core.tool.ToolException(app.fds.core.tool.ErrorCodes.EXECUTION_FAILED, why)

    /** 用户的手在「看它的屏幕」页上点、划。只由那个页面在确认是真手指之后调用。 */
    internal fun byUser(side: Side, x1: Int, y1: Int, x2: Int, y2: Int, ms: Long) { if (sides[side.subject] !== side) return
        val w = side.metrics.widthPixels - 1; val h = side.metrics.heightPixels - 1; fun p(x: Int, y: Int) = "${x.coerceIn(0, w)} ${y.coerceIn(0, h)}"
        val near = kotlin.math.hypot((x2 - x1).toDouble(), (y2 - y1).toDouble()) < 12 * side.metrics.density
        val cmd = if (near && ms < 400) "tap ${p(x1, y1)}" else "swipe ${p(x1, y1)} ${if (near) p(x1, y1) else p(x2, y2)} ${ms.coerceIn(60, 3000)}"
        try { side.used = System.currentTimeMillis(); app.fds.tools.shizuku.ShizukuShell.run("input -d ${side.id} $cmd") } catch (_: Exception) { } }
    /** 用户在那个页面里替它填字。 */
    internal fun typeByUser(side: Side, text: String): Boolean { val s = FdsAccessibilityService.instance ?: return false
        val field = windows(s, side.id).firstNotNullOfOrNull { it.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) } ?: return false
        return field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }) }

    // ---- 让用户看得见 ----

    private val tick: Runnable = Runnable { Thread({ val now = System.currentTimeMillis()
        list().forEach { check(ctx, it.subject); if (now - it.used > IDLE) close(it.subject, "闲置十分钟，AI 的独立屏幕已收起") }
        if (any) main.postDelayed(tick, 60_000) }, "fds-side-tick").start() }

    private fun note() { try {
        val nm = ctx.getSystemService(NotificationManager::class.java); val s = list().firstOrNull()
        if (s == null) { nm.cancel(NOTE); return }
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "AI 独立屏幕", NotificationManager.IMPORTANCE_LOW))
        fun go(code: Int, close: Side?) = PendingIntent.getActivity(ctx, code, Intent(ctx, SideViewActivity::class.java).putExtra("close", close != null).putExtra("subject", close?.subject).putExtra("screen", close?.id ?: -1).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(NOTE, Notification.Builder(ctx, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_view).setOngoing(true).setOnlyAlertOnce(true)
            .setContentTitle(list().joinToString("、") { it.name } + " 正在独立屏幕上执行任务").setContentText("不占用您的屏幕，可正常使用手机。点击查看")
            .setContentIntent(go(1, null)).apply { val l = list(); l.forEachIndexed { i, x -> addAction(Notification.Action.Builder(null, if (l.size == 1) "关闭该屏幕" else "关闭「${x.name.take(8)}」的屏幕", go(2 + i, x)).build()) } }.build())
    } catch (_: Exception) { } }
}
