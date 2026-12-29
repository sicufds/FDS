package app.fds.plugin

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.WindowInsets
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.FdsApp
import app.fds.FdsTheme
import app.fds.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 真的打开写插件的页面，用手指点「运行」。
 * 1.9.296 的底部按钮有一截在屏幕外面，点不到；用无障碍点击测不出来，所以这里只用真实触摸，并核对按钮整个都在屏幕里。
 */
class PluginPageDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val prefs = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    private var saved: Map<String, String?> = emptyMap()
    private var settings: Map<String, String> = emptyMap()
    private lateinit var page: MainActivity

    @Before fun setUp() {
        check(ctx.packageName == "app.fds.android.securitytest")
        saved = listOf("cage_records_v1", "principal_policies").associateWith { prefs.getString(it, null) }
        Plugins.all(ctx).forEach { Plugins.remove(ctx, it.id) }
        // 模拟器的键盘碰到真实触摸后，会弹出整屏的「试试手写笔」教程，挡住页面。自己准备好，不靠别的测试先跑过
        settings = mapOf("show_ime_with_hard_keyboard" to "1", "stylus_handwriting_enabled" to "0").mapValues { (k, v) -> shell("settings get secure $k").decodeToString().trim().also { shell("settings put secure $k $v") } }
    }
    @After fun tearDown() {
        if (::page.isInitialized) inst.runOnMainSync { page.finish() }
        for ((k, v) in settings) shell(if (v == "null" || v.isEmpty()) "settings delete secure $k" else "settings put secure $k $v")
        Plugins.all(ctx).forEach { Plugins.remove(ctx, it.id) }
        prefs.edit().apply { for ((k, v) in saved) if (v == null) remove(k) else putString(k, v) }.commit()
    }
    private fun shell(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(c)).use { it.readBytes() }

    private fun find(hit: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 34) inst.uiAutomation.clearCache()
        fun visit(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? { if (n == null) return null; if (hit(n)) return n; for (i in 0 until n.childCount) visit(n.getChild(i))?.let { return it }; return null }
        return visit(inst.uiAutomation.rootInActiveWindow)
    }
    private fun wait(what: String, hit: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        val end = SystemClock.uptimeMillis() + 60_000
        while (SystemClock.uptimeMillis() < end) { find(hit)?.let { return it }; Thread.sleep(200) }
        val seen = ArrayList<String>(); find { n -> n.text?.let { seen.add(it.toString().take(30)) }; false }
        throw AssertionError("not shown: $what; seen=$seen")
    }
    private fun text(t: String) = wait(t) { it.text?.toString() == t }
    /** 可点的那一整块，不只是上面的字。 */
    private fun button(t: String): Rect { var n: AccessibilityNodeInfo? = text(t); while (n != null && !n.isClickable) n = n.parent; return Rect().also { (n ?: error("$t is not clickable")).getBoundsInScreen(it) } }
    private fun tap(r: Rect) {
        val at = SystemClock.uptimeMillis()
        for ((a, d) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 60L)) {
            val e = MotionEvent.obtain(at, at + d, a, r.exactCenterX(), r.exactCenterY(), 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            assertTrue("touch $r", inst.uiAutomation.injectInputEvent(e, true)); e.recycle(); Thread.sleep(60)
        }
    }
    /** 手指能碰到的范围：去掉手势条，键盘开着时再去掉键盘。 */
    private fun reachable(): Rect {
        val m = page.windowManager.currentWindowMetrics; val r = Rect(m.bounds)
        val bars = m.windowInsets.getInsets(WindowInsets.Type.systemBars()); r.top += bars.top; r.bottom -= bars.bottom
        inst.uiAutomation.windows.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.let { k -> val b = Rect().also { k.getBoundsInScreen(it) }; if (b.height() > 200) r.bottom = minOf(r.bottom, b.top) }
        return r
    }
    private fun words(n: android.view.accessibility.AccessibilityNodeInfo?): String = if (n == null) "" else listOfNotNull(n.text, n.contentDescription).joinToString("") { " " + it } + (0 until n.childCount).joinToString("") { words(n.getChild(it)) }
    private fun inside(t: String): Rect = button(t).also { b -> assertTrue("$t $b must be inside ${reachable()}, windows " + inst.uiAutomation.windows.joinToString { w -> "${w.type}/${w.displayId}/${w.title}/" + Rect().also { w.getBoundsInScreen(it) }.toShortString() + if (w.type == 2) words(w.root).take(600) else "" }, reachable().contains(b) && b.height() >= 40 * page.resources.displayMetrics.density) }

    /** 真的露在屏幕上，没有被键盘或底部按钮挡住。 */
    private fun seen(t: String) { text(t); Thread.sleep(1_000); val b = Rect().also { text(t).getBoundsInScreen(it) }; assertTrue("$t $b in ${reachable()}", reachable().contains(b) && b.bottom <= button("运行").top) }

    private lateinit var out: PluginConsole
    private fun over() { val end = SystemClock.uptimeMillis() + 10_000; while (out.running && SystemClock.uptimeMillis() < end) Thread.sleep(50); assertEquals(PluginSession.Outcome(true), out.result) }

    @Test fun runIsReachableWithAFingerWithAndWithoutTheKeyboard() {
        inst.uiAutomation.serviceInfo = inst.uiAutomation.serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        // 代码比一屏长、输出也比一屏长：运行后直接看到最后的输出，不能让人去找
        val code = "for (let i = 0; i < 60; i++) print(\"第 \" + i + \" 行\")\nprint(\"碰到了\")" + "\n// 说明".repeat(40)
        val p = Plugins.create(ctx, "点一下"); Plugins.saveCode(ctx, p.id, code); out = PluginConsole.of(p.id)
        page = inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        inst.runOnMainSync { page.setContent { FdsTheme { PluginPage(p.id, {}) {} } } }
        // 标题没有钻到状态栏下面，底部按钮整个露在外面
        val head = Rect().also { text("点一下").getBoundsInScreen(it) }; assertTrue("title $head in ${reachable()}", head.top >= reachable().top)
        text("运行"); Thread.sleep(800); tap(inside("运行"))
        // 系统组件太旧、跑不了插件的手机：不能只是失败，要在页面上说清楚怎么办
        val old = try { PluginSandbox.open(ctx).close(); false } catch (e: IllegalStateException) { if (e.message != PluginSandbox.TOO_OLD) throw e; true }
        android.util.Log.i("FdsLive", "NOTICE plugin page: runtime too old $old")
        if (old) { wait("why it cannot run") { it.text?.toString()?.contains("Android System WebView") == true }; return }
        seen("碰到了"); over()

        // 打开键盘：按键条和「运行」都要在键盘上面
        tap(button("代码")); text("print")
        val full = reachable().bottom; val field = wait("editor") { it.isEditable }; val f = Rect().also { field.getBoundsInScreen(it) }
        tap(Rect(f.left + 60, f.top + 20, f.left + 120, f.top + 60))
        val end = SystemClock.uptimeMillis() + 20_000; while (reachable().bottom == full && SystemClock.uptimeMillis() < end) Thread.sleep(200)
        assertTrue("keyboard did not open", reachable().bottom < full); Thread.sleep(800)
        inside("print"); val busy = System.currentTimeMillis() + 10_000; while ((ctx.applicationContext as FdsApp).runner.plugins.busy && System.currentTimeMillis() < busy) Thread.sleep(50)
        inst.runOnMainSync { out.lines.clear() }; tap(inside("运行")); seen("碰到了"); over()
        assertEquals("the keyboard must be gone", full, reachable().bottom); assertEquals(code, Plugins.code(ctx, p.id))
    }
}
