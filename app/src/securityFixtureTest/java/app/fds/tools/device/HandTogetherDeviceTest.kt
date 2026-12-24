package app.fds.tools.device

import android.app.UiAutomation
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.ParcelFileDescriptor
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.CageRuntime
import app.fds.tools.screen.FdsAccessibilityService
import app.fds.tools.screen.HandWatch
import app.fds.tools.screen.ScreenPrivacy
import app.fds.tools.user.HelpMark
import app.fds.tools.user.HelpTool
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** 真的无障碍手势和「人手」（shell 发的触摸）一起上：AI 等人手离开，不会点两次；圈出地方请人动手。 */
class HandTogetherDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation(); private val ctx = inst.targetContext
    private val ui = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES); private val wm = ctx.getSystemService(WindowManager::class.java)
    private val pool = Executors.newCachedThreadPool(); private val clicks = AtomicInteger(); private var pad: View? = null; private val at = IntArray(2)
    private fun sh(c: String) = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(c)).use { it.readBytes().decodeToString() }
    private fun until(what: String, ms: Long = 20_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!ok()) { assertTrue("$what · front=${CageRuntime.visibleApps()}", System.currentTimeMillis() < end); Thread.sleep(50) } }
    private val s get() = FdsAccessibilityService.instance!!
    /** 拨号应用标题栏附近的空白处。人手按这里不会改变画面。 */
    private val blank by lazy { val m = ctx.resources.displayMetrics; "${m.widthPixels / 2} ${(m.density * 6).toInt()}" }

    @Before fun setUp() {
        check(ctx.packageName == "app.fds.android.securitytest"); sh("settings put global hide_error_dialogs 1"); sh("appops set " + ctx.packageName + " SYSTEM_ALERT_WINDOW allow")
        sh("settings put secure enabled_accessibility_services " + ctx.packageName + "/" + FdsAccessibilityService::class.java.name); sh("settings put secure accessibility_enabled 1")
        sh("wm dismiss-keyguard"); sh("cmd statusbar collapse"); until("accessibility", 40_000) { FdsAccessibilityService.instance?.rootInActiveWindow != null }
        sh("am start -W -a android.intent.action.DIAL -d tel:1"); until("dialer") { CageRuntime.visibleApps()?.singleOrNull()?.contains("dialer") == true }; Thread.sleep(1500)
        inst.runOnMainSync { val v = View(ctx).apply { setBackgroundColor(Color.GRAY); setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_UP) clicks.incrementAndGet(); true } }
            wm.addView(v, WindowManager.LayoutParams(300, 200, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE)); pad = v }
        until("pad") { pad!!.getLocationOnScreen(at); pad!!.isLaidOut && at[1] > 0 }; HandWatch.arm(s); Thread.sleep(500)
    }
    @After fun tearDown() {
        inst.runOnMainSync { pad?.let { wm.removeViewImmediate(it) } }; sh("cmd statusbar collapse"); sh("input keyevent 3")
        sh("settings put secure enabled_accessibility_services null"); sh("settings put secure accessibility_enabled 0"); val end = System.currentTimeMillis() + 5000; while (FdsAccessibilityService.instance != null && System.currentTimeMillis() < end) Thread.sleep(100)
    }
    private fun tap(quick: Boolean = false) = s.tapAt(at[0] + 150, at[1] + 100, 60, quick)

    @Test fun theAiWaitsForTheHandAndTapsOnce() {
        assertTrue(tap()); until("first") { clicks.get() == 1 }; assertFalse("自己的点击不能当成人手", HandWatch.busy())
        sh("input tap $blank"); until("the hand is noticed", 2000) { HandWatch.busy() }
        val t = System.currentTimeMillis(); assertTrue(tap()); assertTrue("waited ${System.currentTimeMillis() - t}", System.currentTimeMillis() - t > 300); until("second") { clicks.get() == 2 }
        // 手一直按着慢慢动：点击被系统取消，等手离开再点，总共只算一下
        val hand = pool.submit { val (x, y) = blank.split(' ').map(String::toInt); sh("input swipe ${x - 60} $y ${x + 60} $y 3500") }; Thread.sleep(1200)
        val r = runCatching { tap() }; hand.get(10, TimeUnit.SECONDS); Thread.sleep(500); android.util.Log.i("FdsLive", "NOTICE hand: during a long drag -> $r, clicks ${clicks.get()}")
        if (r.isSuccess) assertEquals(if (r.getOrThrow()) 3 else 2, clicks.get()) else { assertTrue("$r", HandWatch.NOT_A_FAILURE in r.exceptionOrNull()!!.message!!); assertEquals(2, clicks.get()) }
    }

    @Test fun aPersonIsShownWhereAndTheAnswerComesBack() {
        fun ask(vararg more: Pair<String, Int>) = pool.submit(Callable { ScreenPrivacy.underCage(true) { HelpTool().execute(buildJsonObject { put("request", "点一下圈住的地方"); more.forEach { put(it.first, it.second) } }) } })
        fun button(name: String, f: java.util.concurrent.Future<*>): View { val out = ArrayList<View>(); until("bar") { if (f.isDone) f.get(); HelpMark.showing?.isLaidOut == true }; HelpMark.showing!!.findViewsWithText(out, name, View.FIND_VIEWS_WITH_TEXT); return out.first { it is TextView && it.isClickable } }
        fun press(name: String, f: java.util.concurrent.Future<*>) { val v = button(name, f); Thread.sleep(500); val p = IntArray(2); v.getLocationOnScreen(p); sh("input tap ${p[0] + v.width / 2} ${p[1] + v.height / 2}") }
        fun JsonObject.done() = this["done"]!!.jsonPrimitive.boolean
        ask().let { f -> press("做好了", f); assertTrue(f.get(10, TimeUnit.SECONDS).done()) }; until("closed") { HelpMark.showing == null }
        ask().let { f -> press("不帮", f); val r = f.get(10, TimeUnit.SECONDS); assertFalse(r.done()); assertTrue(r["declined"]!!.jsonPrimitive.boolean) }; until("closed") { HelpMark.showing == null }
        val m = ctx.resources.displayMetrics
        ask("x" to m.widthPixels / 2, "y" to m.heightPixels / 2).let { f -> button("做好了", f); assertTrue("AI 不能替人点", runCatching { !tap() }.getOrDefault(true)); Thread.sleep(500); assertFalse(f.isDone)
            // 人碰了屏幕，画面也变了：不用点按钮
            sh("input tap $blank"); sh("am start -a android.intent.action.DIAL -d tel:12345"); assertTrue(f.get(15, TimeUnit.SECONDS).done()) }; until("closed") { HelpMark.showing == null }
        val t = System.currentTimeMillis(); assertFalse(ask("seconds" to 10).get(20, TimeUnit.SECONDS).done()); assertTrue(System.currentTimeMillis() - t >= 9_500)
    }
}
