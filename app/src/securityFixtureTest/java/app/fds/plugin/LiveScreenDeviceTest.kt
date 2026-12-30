package app.fds.plugin

import android.app.UiAutomation
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.WindowManager
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.CageRuntime
import app.fds.FdsApp
import app.fds.Principals
import app.fds.core.kernel.SelfGuard
import app.fds.core.cage.Ban
import app.fds.core.cage.Cage
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.cage.CageRecord
import app.fds.core.cage.Kind
import app.fds.core.tool.ToolException
import app.fds.tools.screen.FdsAccessibilityService
import app.fds.tools.screen.HeldFingers
import app.fds.tools.screen.ScreenPrivacy
import app.fds.tools.screen.Strokes
import app.fds.tools.screen.SwipeTool
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 真的录屏通道、真的窗口：拨号应用在前面，上面放一块已知位置和颜色的方块，让插件去找。 */
class LiveScreenDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val app get() = ctx.applicationContext as FdsApp
    private val ui = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val prefs = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var saved: Map<String, String?> = emptyMap()
    private var mark: View? = null
    /** 正在看的那个插件的输出。 */
    @Volatile private var cur = "none"
    private fun con() = PluginConsole.of(cur)
    private fun sh(c: String) = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(c)).use { it.readBytes().decodeToString() }
    private fun until(what: String, ms: Long = 40_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { if (ok()) return; Thread.sleep(100) }
        throw AssertionError("$what · front=${CageRuntime.visibleApps()} out=${con().lines.toList()} result=${con().result}") }

    @Before fun setUp() {
        check(ctx.packageName == "app.fds.android.securitytest")
        saved = listOf("cage_records_v1", "principal_policies").associateWith { prefs.getString(it, null) }
        Plugins.all(ctx).forEach { Plugins.remove(ctx, it.id) }
        sh("settings put global hide_error_dialogs 1"); sh("appops set " + ctx.packageName + " SYSTEM_ALERT_WINDOW allow")
        // 代替用户在系统窗口里点「开始」
        sh("appops set " + ctx.packageName + " PROJECT_MEDIA allow"); sh("pm grant " + ctx.packageName + " android.permission.POST_NOTIFICATIONS")
        sh("settings put secure enabled_accessibility_services " + ctx.packageName + "/" + FdsAccessibilityService::class.java.name); sh("settings put secure accessibility_enabled 1")
        sh("wm dismiss-keyguard"); sh("cmd statusbar collapse"); until("accessibility") { FdsAccessibilityService.instance?.rootInActiveWindow != null }
        dial()
    }
    @After fun tearDown() {
        app.runner.stopAll(); mark?.let { v -> inst.runOnMainSync { wm.removeViewImmediate(v) } }
        sh("cmd statusbar collapse"); sh("input keyevent 3"); Plugins.all(ctx).forEach { Plugins.remove(ctx, it.id) }
        prefs.edit().apply { for ((k, v) in saved) if (v == null) remove(k) else putString(k, v) }.commit()
        sh("settings put secure enabled_accessibility_services null"); sh("settings put secure accessibility_enabled 0"); sh("appops set " + ctx.packageName + " PROJECT_MEDIA default")
        val end = System.currentTimeMillis() + 5000; while (FdsAccessibilityService.instance != null && System.currentTimeMillis() < end) Thread.sleep(100)
    }
    private fun other(): String? = CageRuntime.visibleApps()?.singleOrNull()?.takeIf { it != ctx.packageName && "settings" !in it }
    private fun dial() { sh("am start -W -a android.intent.action.DIAL"); until("dialer in front") { other() == phone } }
    /** 拨号应用的包名。切换动画里桌面也会短暂算「前面的应用」，要等的是它，不是随便哪个。 */
    private val phone by lazy { ctx.packageManager.resolveActivity(android.content.Intent(android.content.Intent.ACTION_DIAL), 0)!!.activityInfo.packageName }
    /** 不能加「不可触摸」：安卓 12 起会把这种悬浮窗变成半透明，颜色就不准了。 */
    private fun paint(c: Int) = inst.runOnMainSync {
        val v = mark ?: View(ctx).also { mark = it; wm.addView(it, WindowManager.LayoutParams(300, 200, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE)) }
        v.setBackgroundColor(c) }
    private fun level(p: Plugins.Plugin, r: CageRecord) { assertTrue(prefs.edit().putString("cage_records_v1", JsonObject(mapOf(p.subject to Cage.encode(r))).toString()).commit()); Principals.invalidate(p.subject) }
    private fun plugin(vararg x: PluginPermission): Plugins.Plugin { val p = Plugins.create(ctx, "看一看"); Plugins.saveAbout(ctx, p.id) { it.copy(permissions = x.toSet()) }; return Plugins.get(ctx, p.id)!! }
    private fun start(p: Plugins.Plugin, code: String): () -> String {
        until("runner free") { !app.runner.plugins.busy }; cur = p.id; inst.runOnMainSync { con().begin() }
        val done = CountDownLatch(1); var said = ""; assertTrue(app.runner.startPlugin(PluginRun(p, code)) { said = it; done.countDown() })
        return { assertTrue("no answer; out=${con().lines.toList()}", done.await(90, TimeUnit.SECONDS)); inst.waitForIdleSync(); Thread.sleep(200); said }
    }
    private fun lines() = con().lines.toList()

    @Test fun aPluginSeesTheScreenAsItChangesAndPointsToTheRightPlace() {
        paint(Color.RED); val at = IntArray(2); until("mark placed") { mark!!.getLocationOnScreen(at); mark!!.isLaidOut && at[1] > 0 }
        val p = plugin(PluginPermission.SCREEN, PluginPermission.FILES); level(p, CageRecord(Level.T))
        val end = start(p, """
            const cam = await watch()
            let f = await cam.next()
            print("middle " + await f.color(Math.round(f.width / 2), Math.round(f.height / 2)))
            let red = await f.find("#ff0000", {near: 12, min: 20000})
            while (!red.length) { f = await cam.next(); red = await f.find("#ff0000", {near: 12, min: 20000}) }
            print("red " + JSON.stringify(red[0]))
            print("size " + f.width + "x" + f.height)
            const card = await f.cut(red[0])
            const raw = await f.pixels({area: red[0], width: 2, height: 2})
            print("raw " + raw.data.length + " " + Array.from(raw.data.slice(0, 4)).join(","))
            const seen = await f.match(card, {like: 0.95})
            print("match " + seen.some(h => Math.abs(h.left - red[0].left) < 4 && Math.abs(h.top - red[0].top) < 4))
            let n = 0, sum = 0
            while (true) {
              f = await cam.next()
              const c = await f.color(red[0])
              n++; sum += f.still ? 0 : f.age
              const v = parseInt(c.slice(5), 16)
              if (v > 200) break
            }
            print("blue after " + n + " frames, average age " + Math.round(sum / n))
            await card.save("/sdcard/Download/fds_live_test_" + Date.now() + ".png").then(() => print("saved"), e => print("not saved: " + e.message))
            await cam.stop()
        """.trimIndent())
        until("red found") { lines().any { it.startsWith("match") } }; paint(Color.BLUE)
        assertEquals("插件运行完成", end()); val out = lines(); println("LIVE $out"); android.util.Log.i("FdsLive", out.toString())
        val (w, h) = LiveScreen.size(ctx); assertTrue("$out", "size ${w}x$h" in out || out.any { it.startsWith("size ") && it.substringAfter("size ").split('x').map(String::toInt).let { (a, b) -> kotlin.math.abs(a - w) < 4 && kotlin.math.abs(b - h) < 4 } })
        val r = Regex("\"(left|top|right|bottom)\":(\\d+)").findAll(out.first { it.startsWith("red") }).associate { it.groupValues[1] to it.groupValues[2].toInt() }
        for ((k, v) in mapOf("left" to at[0], "top" to at[1], "right" to at[0] + 300, "bottom" to at[1] + 200)) assertTrue("$k $v in $out", kotlin.math.abs(r.getValue(k) - v) <= 6)
        assertTrue("$out", "raw 16 255,0,0,255" in out && "match true" in out && out.any { it.startsWith("blue after") })
        assertNull(LiveDesk.of(p.subject))
    }

    /** 屏幕多大不用权限就能问，转屏跟着变；开了「直接看屏幕」，系统不弹窗也能一直看，系统的开关马上还原，没开的插件不沾光。 */
    @Test fun theSizeIsFreeAndAllowedPluginsStartWithoutTheSystemWindow() {
        val turn = LiveShare.turn; val can = LiveShare.can; val asked = java.util.Collections.synchronizedList(ArrayList<Boolean>()); fun op() = sh("appops get " + ctx.packageName + " PROJECT_MEDIA").trim()
        try {
            val none = plugin(); level(none, CageRecord(Level.Z)); val (w, h) = LiveScreen.size(ctx); val ask = "const { width, height } = await screen.size()\nprint(width + 'x' + height)"
            assertEquals("插件运行完成", start(none, ask)()); assertEquals(listOf("${w}x$h"), lines())
            sh("cmd window user-rotation lock 1"); until("turned: ${LiveScreen.size(ctx)}") { LiveScreen.size(ctx).let { it.first > it.second } }; Thread.sleep(500); assertEquals("插件运行完成", start(none, ask)()); assertEquals(listOf("${h}x$w"), lines())
            sh("cmd window user-rotation lock 0"); until("turned back") { LiveScreen.size(ctx) == w to h }; Thread.sleep(800); dial()

            sh("appops set " + ctx.packageName + " PROJECT_MEDIA default"); LiveShare.can = { true }; LiveShare.turn = { c, on -> asked.add(on); sh("appops set " + c.packageName + " PROJECT_MEDIA " + if (on) "allow" else "default"); true }
            paint(Color.RED); val p = plugin(PluginPermission.SCREEN); level(p, CageRecord(Level.T)); LiveShare.put(ctx, p.id, true); assertTrue(LiveShare.on(ctx, p.id))
            // 系统的开关还原以后，画面不能断
            val end = start(p, "const cam = await watch()\nconst t = Date.now()\nlet n = 0\nwhile (Date.now() - t < 6000) { await cam.next(); n++ }\nprint('frames ' + n)")
            until("switched back: $asked ${op()}", 20_000) { asked.toList() == listOf(true, false) }; until("really off", 5_000) { "allow" !in op() }; for (c in listOf(Color.BLUE, Color.RED, Color.GREEN)) { Thread.sleep(1_000); paint(c) }
            assertEquals("${lines()}", "插件运行完成", end()); android.util.Log.i("FdsLive", "NOTICE direct: ${lines()}"); assertTrue("${lines()}", lines().last().substringAfter("frames ").toInt() >= 4)
            // 没开的插件：系统照样弹窗，等着用户
            val q = plugin(PluginPermission.SCREEN); level(q, CageRecord(Level.T)); assertFalse(LiveShare.on(ctx, q.id)); asked.clear(); val wait = start(q, "await watch()\nprint('started')")
            until("the system asks", 20_000) { LiveScreen.ask != null && ui.windows.isNotEmpty() && ui.rootInActiveWindow?.packageName?.toString() == "com.android.systemui" }; assertTrue("$asked", true !in asked); assertTrue(lines().isEmpty()); app.runner.stopAll(); wait(); sh("input keyevent 4")
            Plugins.remove(ctx, p.id); assertFalse(LiveShare.on(ctx, p.id))
        } finally { LiveShare.turn = turn; LiveShare.can = can; sh("cmd window user-rotation free"); sh("appops set " + ctx.packageName + " PROJECT_MEDIA allow") }
    }

    /** 用手指在停住的画面上框，框的位置对得上屏幕；框的时候别的都不能动；跳过得到空；存的东西下次还在。 */
    @Test fun aPersonDrawsABoxAndNotesStay() {
        paint(Color.RED); val p = plugin(PluginPermission.SCREEN); level(p, CageRecord(Level.T)); val (w, h) = LiveScreen.size(ctx)
        fun find(v: View, ok: (View) -> Boolean): View? = if (ok(v)) v else (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it), ok) } }
        fun press(name: String) { val v = find(PluginMark.showing!!) { it is android.widget.TextView && it.text == name && it.isShown }!!; val at = IntArray(2); v.getLocationOnScreen(at); sh("input tap ${at[0] + v.width / 2} ${at[1] + v.height / 2}") }
        fun shown() { until("the picture to draw on") { PluginMark.showing?.let { it.isLaidOut } == true }; Thread.sleep(700) }
        val end = start(p, """
            const cam = await watch({scale: 1})
            const f = await cam.next()
            const got = await f.mark(["甲", "乙"])
            print("drawn " + got.length + " " + got[0].name + " " + got[0].box)
            print("skipped " + (await f.mark(["甲", "乙"], {boxes: got})))
            await store.set("记", {n: 7})
            print("kept " + (await store.get("记")).n + " " + (await store.get("没有", "空")) + " " + (await store.keys()))
            await cam.stop()
        """.trimIndent())
        shown(); assertTrue("nobody else may act", SelfGuard.active()); press("乙"); Thread.sleep(300)
        val sheet = find(PluginMark.showing!!) { it.javaClass.simpleName == "Sheet" }!!; val at = IntArray(2); sheet.getLocationOnScreen(at); val k = minOf(sheet.width.toFloat() / w, sheet.height.toFloat() / h); val ox = at[0] + (sheet.width - w * k) / 2; val oy = at[1] + (sheet.height - h * k) / 2
        fun x(v: Int) = (ox + v * k).toInt()
        fun y(v: Int) = (oy + v * k).toInt()
        sh("input swipe ${x(w / 4)} ${y(h / 4)} ${x(w * 3 / 4)} ${y(h / 2)} 400"); Thread.sleep(400); press("完成")
        until("first answer") { lines().any { it.startsWith("drawn") } }; shown(); press("跳过这张"); assertEquals("${lines()}", "插件运行完成", end()); val out = lines()
        val b = out.first { it.startsWith("drawn") }.also { assertTrue(it, it.startsWith("drawn 1 乙 ")) }.substringAfterLast(' ').split(',').map { it.toInt() }; for ((v, want) in b zip listOf(w / 4, h / 4, w * 3 / 4, h / 2)) assertTrue("$b", kotlin.math.abs(v - want) <= 8)
        assertTrue("$out", "skipped null" in out && "kept 7 空 记" in out); assertNull(PluginMark.showing); assertEquals("插件运行完成", start(p, "print((await store.get('记')).n)")()); assertEquals(listOf("7"), lines())
        Plugins.remove(ctx, p.id); assertFalse(java.io.File(ctx.filesDir, "plugins/${p.id}").exists())
    }

    /** 快速滑动：起点、终点、时长都准，滑完就返回，不等着看画面。 */
    @Test fun aQuickSwipeIsExactAndDoesNotWait() {
        val seen = java.util.Collections.synchronizedList(ArrayList<Triple<Int, Float, Float>>()); val at = IntArray(2)
        val pad = java.util.concurrent.atomic.AtomicReference<View>()
        inst.runOnMainSync {
            val v = View(ctx).apply { setBackgroundColor(Color.GRAY); setOnTouchListener { _, e -> seen.add(Triple(e.actionMasked, e.rawX, e.rawY)); true } }; pad.set(v)
            wm.addView(v, WindowManager.LayoutParams(280, 200, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE))
        }
        try {
            until("pad placed") { pad.get().getLocationOnScreen(at); pad.get().isLaidOut && at[1] > 0 }; Thread.sleep(500)
            val y = at[1] + 100; val from = at[0] + 40; val to = at[0] + 240
            fun swipe(ms: Int): Long { seen.clear(); val t = android.os.SystemClock.elapsedRealtime()
                SwipeTool().execute(kotlinx.serialization.json.buildJsonObject { for ((k, v) in mapOf("x1" to from, "y1" to y, "x2" to to, "y2" to y, "duration_ms" to ms)) put(k, JsonPrimitive(v)); put("quick", JsonPrimitive(true)) })
                return android.os.SystemClock.elapsedRealtime() - t }
            // 快，但不跳过权限：没有级别、前面的应用也不在名单里，一样被拦
            val no = runCatching { swipe(100) }.exceptionOrNull(); assertTrue("$no", no is ToolException); assertTrue("$seen", seen.isEmpty())
            for (ms in listOf(100, 40, 20)) {
                val took = ScreenPrivacy.underCage(true) { swipe(ms) }; until("finger up after $ms took $took: ${seen.toList()}") { seen.lastOrNull()?.first == android.view.MotionEvent.ACTION_UP }
                android.util.Log.i("FdsLive", "swipe $ms took $took: $seen")
                assertEquals("$seen", Triple(android.view.MotionEvent.ACTION_DOWN, from.toFloat(), y.toFloat()), seen.first()); assertEquals("$seen", to.toFloat(), seen.last().second, 1f); assertEquals("$seen", y.toFloat(), seen.last().third, 1f)
                assertTrue("$ms took $took", took < ms + 700)
            }
        } finally { inst.runOnMainSync { wm.removeViewImmediate(pad.get()) } }
        val (w, h) = LiveScreen.size(ctx); val p = plugin(PluginPermission.SCREEN); level(p, CageRecord(Level.T))
        val code = "const t = Date.now()\nfor (let i = 0; i < 10; i++) await swipe({ x: ${w / 2 - 40}, y: ${h / 2} }, { x: ${w / 2 + 40}, y: ${h / 2} }, 60)\nprint((Date.now() - t) / 10)"
        val had = prefs.getBoolean("allow_touch", false)
        try {
            // 听用户的「点击与滑动」开关：关着就不动，打开后马上能用，不沿用上一次的
            prefs.edit().putBoolean("allow_touch", false).commit(); assertTrue(start(p, code)().contains("尚未在 FDS 中开启"))
            prefs.edit().putBoolean("allow_touch", true).commit(); assertEquals("插件运行完成", start(p, code)())
        } finally { prefs.edit().putBoolean("allow_touch", had).commit() }
        android.util.Log.i("FdsLive", "plugin swipe ${lines()}"); assertTrue("${lines()}", lines().single().toDouble() < 900)
    }

    /** 同一帧上 44 块一次算完：和一块一块取像素算出来的一样，并且更快；换了应用，旧的一帧不能再算。 */
    @Test fun aBatchGivesTheSameNumbersAsReadingEachPiece() {
        paint(Color.RED); val at = IntArray(2); until("mark placed") { mark!!.getLocationOnScreen(at); mark!!.isLaidOut && at[1] > 0 }
        val p = plugin(PluginPermission.SCREEN); level(p, CageRecord(Level.T))
        val end = start(p, """
            print("info " + (await vision.info()).features.join(","))
            const batch = await vision.batch({templates: [{key: "edge", width: 4, height: 2, data: new Float32Array([0, 0, 1, 1, 0, 0, 1, 1])}]})
            const cam = await watch({scale: 2})
            let f = await cam.next(), red = await f.find("#ff0000", {near: 12, min: 20000})
            while (!red.length) { f = await cam.next(); red = await f.find("#ff0000", {near: 12, min: 20000}) }
            const areas = []; for (let i = 0; i < 44; i++) { const l = 4 + i % 11 * 20, t = 40 + Math.floor(i / 11) * 120 + i % 11 * 3; areas.push([l, t, l + 96, t + 56]) }
            const dim = (d, k) => Math.min(d[k], d[k + 1], d[k + 2])
            let one = 0, all = 0, bad = 0
            for (let turn = 0; turn < 5; turn++) {
              f = await cam.next()
              let t = await touch.now()
              const old = await Promise.all(areas.map(async area => { const q = await f.pixels({area, width: 48, height: 28}); const c = Array(48).fill(0); for (let k = 0; k < 48 * 28; k++) if (dim(q.data, k * 4) > 90) c[k % 48]++; return c }))
              one += await touch.now() - t; t = await touch.now()
              const r = await batch.run(f, areas.map((area, i) => ({key: "a" + i, op: "columns", area, width: 48, height: 28, threshold: 90})))
              all += await touch.now() - t
              r.results.forEach((v, i) => { if (v.counts.join() !== old[i].join()) bad++ })
              if (r.frameId !== f.id || r.epoch !== f.epoch || r.bounds.join() !== f.bounds.join()) bad++
            }
            print("same " + (bad === 0))
            const n = await batch.run(f, [{key: "whole", op: "find", color: "#ff0000", near: 12, min: 20000}, {key: "red", op: "ratio", area: [red[0].left + 8, red[0].top + 8, red[0].right - 8, red[0].bottom - 8], width: 20, height: 10, low: [200, 0, 0], high: [255, 60, 60]}, {key: "e", op: "ncc", area: areas[0], width: 48, height: 28, templates: ["edge"]}])
            print("red " + n.results[0].hits.some(h => Math.abs(h.left - red[0].left) < 4) + " " + n.results[1].ratio)
            print("NOTICE batch " + Math.round(all / 5) + " ms, one by one " + Math.round(one / 5) + " ms")
            const code = async g => { try { await g(); return "none" } catch (e) { return e.code } }
            const go = () => batch.run(f, [{key: "k", op: "find", color: "#ff0000"}])
            print("wrong " + await code(() => batch.run(f, [{key: "k", op: "ratio", area: [0, 0, 99999, 9]}])))
            print("cut " + await code(async () => batch.run(await f.cut(red[0]), [{key: "k", op: "find", color: "#ff0000"}])))
            const many = await Promise.all([1, 2, 3, 4].map(() => code(go)))
            print("busy " + many.includes("BUSY") + " " + many.includes("none"))
            print("switch now")
            let c = "none"; while (c === "none") { c = await code(go); await sleep(0.05) }
            print("after " + c)
            await cam.stop(); await batch.close(); await batch.close()
            print("closed " + await code(go))
        """.trimIndent())
        until("batch part done") { lines().any { it.startsWith("switch now") } || con().result != null }
        sh("am start -W -n " + ctx.packageName + "/app.fds.MainActivity"); val said = end(); val o = lines(); val all = o.toString() + said
        o.firstOrNull { it.startsWith("NOTICE ") }?.let { android.util.Log.i("FdsLive", it) }
        for (x in listOf("info batch,detect,track,dataset,train,motion", "same true", "red true 1", "wrong ARG", "cut EXPIRED", "busy true true", "after CONTEXT", "closed CLOSED")) assertTrue("$x · $all", x in o)
    }

    /** 验收 1、2：按下、移动 100 次、松开，应用只收到一次按下和一次松开；中途松开马上生效。 */
    @Test fun aHeldFingerStaysDownUntilItIsReleased() {
        val seen = java.util.Collections.synchronizedList(ArrayList<List<Int>>()); val at = IntArray(2); val pad = java.util.concurrent.atomic.AtomicReference<View>(); val s = FdsAccessibilityService.instance!!
        inst.runOnMainSync {
            val v = View(ctx).apply { setBackgroundColor(Color.GRAY); setOnTouchListener { _, e -> seen.add(listOf(e.actionMasked, e.rawX.toInt(), e.rawY.toInt(), e.pointerCount)); true } }; pad.set(v)
            wm.addView(v, WindowManager.LayoutParams(280, 200, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE))
        }
        fun acts() = seen.toList().map { it[0] }.filter { it != android.view.MotionEvent.ACTION_MOVE }
        fun settle() { Thread.sleep(300) }
        try {
            until("pad placed") { pad.get().getLocationOnScreen(at); pad.get().isLaidOut && at[1] > 0 }; Thread.sleep(500)
            fun p(x: Int, y: Int) = Strokes.P(at[0] + x, at[1] + y)
            fun press(vararg l: Strokes.P) = HeldFingers.press(s, l.toList(), null) { null }
            // 100 次，每次 25 毫秒
            var h = press(p(40, 100)); until("finger down") { acts().isNotEmpty() }; assertEquals(listOf(0), acts())
            val t = System.nanoTime(); for (i in 1..100) h.go(listOf(listOf(p(40 + i * 2, 100 + i % 5))), 25); val each = (System.nanoTime() - t) / 1e8 - 25
            assertEquals(listOf(0), acts()); h.release(); settle(); assertEquals(listOf(0, 1), acts())
            assertEquals(listOf(1, at[0] + 240, at[1] + 100, 1), seen.last()); android.util.Log.i("FdsLive", "NOTICE hold: extra per move ${"%.1f".format(each)} ms"); assertTrue("extra $each ms", each < 60)
            h.release(); assertTrue(runCatching { h.go(listOf(listOf(p(50, 50))), 25) }.exceptionOrNull()!!.message!!.contains("手指已松开"))
            // 长长的移动走到一半被叫停
            seen.clear(); h = press(p(40, 50)); val said = java.util.concurrent.atomic.AtomicReference<Throwable>(); val w = Thread { said.set(runCatching { h.go(listOf(listOf(p(240, 50))), 5_000) }.exceptionOrNull()) }.apply { start() }
            Thread.sleep(400); val r = System.nanoTime(); h.release("插件已停止"); val took = (System.nanoTime() - r) / 1_000_000; w.join(2_000); settle()
            assertEquals(listOf(0, 1), acts()); assertTrue("$took ms", took < 500); assertTrue("${said.get()}", said.get()!!.message!!.contains("插件已停止")); android.util.Log.i("FdsLive", "NOTICE hold: released after $took ms")
            // 两根手指
            seen.clear(); h = press(p(100, 100), p(140, 100)); h.go(listOf(listOf(p(40, 100), p(220, 100))), 300); h.release(); settle()
            assertEquals("$seen", listOf(0, 5, 6, 1), acts()); assertEquals(2, seen.maxOf { it[3] })
            // 连点两下
            seen.clear(); assertTrue(s.tapMany(listOf(p(100, 100).let { it.x to it.y }), 2, 50, 80)); settle(); assertEquals(listOf(0, 1, 0, 1), acts())
            // 别的滑动插进来：先松开，再滑
            seen.clear(); h = press(p(60, 60)); assertTrue(s.swipeBetween(at[0] + 40f, at[1] + 150f, at[0] + 200f, at[1] + 150f, 60, exact = true)); settle(); assertEquals(listOf(0, 1, 0, 1), acts()); assertTrue(h.over != null)
            // 3 秒没动静自己松开
            seen.clear(); h = press(p(60, 60)); Thread.sleep(2_000); assertEquals(null, h.over); until("released when idle", 5_000) { h.over != null }; settle(); assertEquals(listOf(0, 1), acts())
            // 停在原地也算按着
            seen.clear(); h = press(p(60, 60)); h.stay(3_600); h.go(listOf(listOf(p(60, 60))), 25); h.go(listOf(listOf(p(90, 60))), 50); assertEquals(listOf(0), acts()); h.release(); settle(); assertEquals(listOf(0, 1), acts())
            // 系统取消了手势（用户碰屏幕时也是这样）：下一次移动要报错。注入的触摸不会触发取消，用另一个手势顶掉它
            h = press(p(60, 60)); s.dispatchGesture(android.accessibilityservice.GestureDescription.Builder().addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(android.graphics.Path().apply { moveTo(at[0] + 200f, at[1] + 50f) }, 0, 20)).build(), null, null); Thread.sleep(300); val lost = runCatching { h.go(listOf(listOf(p(100, 60))), 25) }.exceptionOrNull(); assertTrue("$lost", lost?.message.orEmpty().contains("手指已松开"))
        } finally { HeldFingers.letGo("测试结束"); inst.runOnMainSync { wm.removeViewImmediate(pad.get()) } }
    }

    /** 两组手指同时按着：各走各的、各自松开，谁也不打断谁；浮窗按钮的按下和松开。 */
    @Test fun twoHoldsMoveOnTheirOwnAndAButtonTellsPressFromRelease() {
        class Seen(val act: Int, val at: Map<Int, Pair<Int, Int>>)
        val seen = java.util.Collections.synchronizedList(ArrayList<Seen>()); val at = IntArray(2); val pad = java.util.concurrent.atomic.AtomicReference<View>(); val s = FdsAccessibilityService.instance!!
        fun show(v: View, h: Int) = inst.runOnMainSync { pad.set(v); wm.addView(v, WindowManager.LayoutParams(280, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE)) }
        fun hide() = pad.getAndSet(null)?.let { v -> inst.runOnMainSync { wm.removeViewImmediate(v) } }
        fun acts() = seen.toList().map { it.act }.filter { it != 2 }
        fun p(x: Int, y: Int) = Strokes.P(at[0] + x, at[1] + y)
        fun press(x: Int, y: Int) = HeldFingers.press(s, listOf(p(x, y)), null) { null }
        try {
            show(View(ctx).apply { setBackgroundColor(Color.GRAY); setOnTouchListener { _, e -> seen.add(Seen(e.actionMasked, (0 until e.pointerCount).associate { e.getPointerId(it) to (e.getX(it).toInt() to e.getY(it).toInt()) })); true } }, 200)
            until("pad placed") { pad.get().getLocationOnScreen(at); pad.get().isLaidOut && at[1] > 0 }; Thread.sleep(500)
            // 第一根正在走时按下第二根，两根同时走
            val a = press(40, 40); a.glide(listOf(p(240, 40)), listOf(1_500)); Thread.sleep(300); val b = press(240, 160); assertNull(a.over)
            b.glide(listOf(p(40, 160)), listOf(1_000)); Thread.sleep(1_500)
            assertNull(a.over); assertNull(b.over); assertEquals(p(240, 40), a.where()[0]); assertEquals(p(40, 160), b.where()[0]); assertEquals("${acts()}", listOf(0, 5), acts())
            val both = seen.toList().filter { it.at.size == 2 }; assertTrue("${both.size} events", both.size > 20); for (id in 0..1) { val xs = both.map { it.at.getValue(id).first }; assertTrue("$xs", xs.max() - xs.min() > 100); assertTrue("$xs", xs.zipWithNext { m, n -> kotlin.math.abs(m - n) }.max() < 70) }
            android.util.Log.i("FdsLive", "NOTICE two holds: ${both.size} events, ${a.cost()} ${b.cost()}")
            // 一根停着，另一根走；先松开后按的，先按的还能走
            val stay = Thread { runCatching { a.stay(20_000) } }.apply { start() }; b.go(listOf(listOf(p(140, 160))), 400); assertNull(a.over); b.release(); Thread.sleep(200); assertNull(a.over); assertEquals(6, acts().last())
            a.cancel(); stay.join(2_000); a.go(listOf(listOf(p(100, 40))), 200); assertEquals(p(100, 40), a.where()[0])
            // 再按一根，这次先松开先按的
            val c = press(200, 160); a.release(); Thread.sleep(200); assertNull(c.over)
            // 移动中的位置，安卓会按时间插算，差几个像素；松开那一刻给的是准的
            assertTrue("${seen.last { it.act == 6 }.at}", (100 to 40) in seen.last { it.act == 6 }.at.values); c.go(listOf(listOf(p(100, 160))), 200); assertEquals(p(100, 160), c.where()[0]); c.release(); Thread.sleep(200); assertEquals(100 to 160, seen.last().at.values.single())
            assertEquals("${acts()}", listOf(0, 5, 6, 5, 6, 1), acts()); assertNull(HeldFingers.now)
            // 用完 10 根：再按就说清楚，已经按着的不受影响
            val many = HeldFingers.press(s, (0 until 10).map { p(20 + it * 25, 100) }, null) { null }; assertTrue(runCatching { press(30, 30) }.exceptionOrNull()!!.message!!.contains("最多按 10 根")); assertNull(many.over)
            // 手势被顶掉：两组都要知道
            many.release(); Thread.sleep(200); val d = press(60, 60); val e = press(200, 60)
            s.dispatchGesture(android.accessibilityservice.GestureDescription.Builder().addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(android.graphics.Path().apply { moveTo(at[0] + 200f, at[1] + 150f) }, 0, 20)).build(), null, null)
            Thread.sleep(200); assertTrue(runCatching { d.go(listOf(listOf(p(100, 60))), 100) }.isFailure); until("both let go", 3_000) { d.over != null && e.over != null && HeldFingers.now == null }
            hide()

            // 按钮：外面套着能滚动的一层，按住时手动一动也不会断
            val told = java.util.Collections.synchronizedList(ArrayList<String>())
            val face = PluginPanel(); face.open(kotlinx.serialization.json.Json.parseToJsonElement("[{\"type\":\"button\",\"id\":\"fire\",\"text\":\"按住\"},{\"type\":\"text\",\"text\":\"${"很长 ".repeat(120)}\"}]") as kotlinx.serialization.json.JsonArray) { id, v -> told.add("$id ${v.content}") }
            inst.runOnMainSync { pad.set(android.widget.ScrollView(ctx).apply { addView(face.view(ctx, face.now!!)) }) }; show(pad.get(), 200); at[1] = 0; until("panel placed") { pad.get().getLocationOnScreen(at); pad.get().isLaidOut && at[1] > 0 }; Thread.sleep(500)
            val t0 = android.os.SystemClock.uptimeMillis(); fun touch(act: Int, y: Int, sure: Boolean = true) { val m = android.view.MotionEvent.obtain(t0, android.os.SystemClock.uptimeMillis(), act, at[0] + 140f, at[1] + y.toFloat(), 0).apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }; val ok = ui.injectInputEvent(m, true); assertTrue("touch $act", ok || !sure); m.recycle(); Thread.sleep(60) }
            touch(0, 20); touch(1, 20); until("a click") { told.toList() == listOf("fire true") }; told.clear()
            face.set(kotlinx.serialization.json.Json.parseToJsonElement("{\"id\":\"fire\",\"press\":true}") as JsonObject)
            touch(0, 20); assertEquals(listOf("fire down"), told.toList()); for (y in 22..28 step 2) touch(2, y); assertEquals("手指轻微移动不算松开", listOf("fire down"), told.toList()); touch(2, 180); assertEquals("移出按钮就是松开", listOf("fire down", "fire up"), told.toList()); touch(1, 180); assertEquals(2, told.size); told.clear()
            // 按着的时候界面没了，也算松开
            touch(0, 20); hide(); until("up when it goes away") { told.toList() == listOf("fire down", "fire up") }; touch(1, 20, sure = false)
        } finally { HeldFingers.letGo("测试结束"); hide() }
    }

    /** glide 的验收：收下就返回；每 40 毫秒换一条路线，连续 10 秒，应用只收到一次按下和一次松开，轨迹不跳；中途停下马上松开。 */
    @Test fun aGlidingFingerFollowsTheNewestRouteWithoutLiftingOrJumping() {
        class Seen(val act: Int, val x: Int, val y: Int, val at: Long)
        val seen = java.util.Collections.synchronizedList(ArrayList<Seen>()); val at = IntArray(2); val pad = java.util.concurrent.atomic.AtomicReference<View>(); val s = FdsAccessibilityService.instance!!
        inst.runOnMainSync {
            val v = View(ctx).apply { setBackgroundColor(Color.GRAY); setOnTouchListener { _, e -> for (i in 0 until e.historySize) seen.add(Seen(2, e.getHistoricalX(i).toInt() + at[0], e.getHistoricalY(i).toInt() + at[1], e.getHistoricalEventTime(i))); seen.add(Seen(e.actionMasked, e.rawX.toInt(), e.rawY.toInt(), e.eventTime)); true } }; pad.set(v)
            wm.addView(v, WindowManager.LayoutParams(280, 200, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.OPAQUE))
        }
        fun acts() = seen.toList().map { it.act }.filter { it != 2 }
        fun p(x: Int, y: Int) = Strokes.P(at[0] + x, at[1] + y)
        fun far(a: Strokes.P, b: Seen) = kotlin.math.hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble())
        try {
            until("pad placed") { pad.get().getLocationOnScreen(at); pad.get().isLaidOut && at[1] > 0 }; Thread.sleep(500)
            val h = HeldFingers.press(s, listOf(p(40, 100)), null) { null }; until("down") { seen.isNotEmpty() }
            val t = System.nanoTime(); h.glide(listOf(p(240, 100)), listOf(1_000)); val took = (System.nanoTime() - t) / 1e6; assertTrue("$took ms", took < 20)
            Thread.sleep(500); val mid = seen.last(); assertTrue("half way: ${mid.x - at[0]}", mid.x - at[0] in 100..190); Thread.sleep(700); assertEquals(at[0] + 240f, seen.last().x.toFloat(), 3f)
            // 画圈，每 40 毫秒给一条 250 毫秒的新路线
            val began = System.nanoTime(); var worst = 0.0; var slow = 0.0; var n = 0
            fun ring(ms: Double) = p((140 + 90 * Math.cos(ms / 400)).toInt(), (100 + 70 * Math.sin(ms / 400)).toInt())
            while (System.nanoTime() - began < 10_000_000_000L) { val now = (System.nanoTime() - began) / 1e6; val a = System.nanoTime(); val here = h.glide((1..5).map { ring(now + it * 50) }, (1..5).map { it * 50 }); val up = android.os.SystemClock.uptimeMillis(); slow = maxOf(slow, (System.nanoTime() - a) / 1e6)
                if (n++ > 10) seen.toList().lastOrNull { it.at <= up }?.let { worst = maxOf(worst, far(here, it)) }; Thread.sleep(40) }
            val path = seen.toList().filter { it.act == 2 }; val jump = path.drop(20).zipWithNext { a, b -> kotlin.math.hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()) }.max()
            android.util.Log.i("FdsLive", "NOTICE glide: $n routes, accepted in at most ${"%.1f".format(slow)} ms, off by at most ${"%.0f".format(worst)} px, largest step ${"%.0f".format(jump)} px, ${h.cost()}")
            assertEquals(listOf(0), acts()); assertTrue("jump $jump", jump < 60); assertTrue("worst $worst", worst < 60)
            // 走到一半停下
            h.glide(listOf(p(40, 40)), listOf(2_000)); Thread.sleep(300); val r = System.nanoTime(); h.release("插件已停止"); val off = (System.nanoTime() - r) / 1e6; Thread.sleep(200)
            assertEquals(listOf(0, 1), acts()); assertTrue("released after $off ms", off < 100); assertTrue(runCatching { h.glide(listOf(p(50, 50)), listOf(100)) }.exceptionOrNull()!!.message!!.contains("手指已松开：插件已停止"))
            // move 让路线作废；走完之后 3 秒没动静才松开
            seen.clear(); val k = HeldFingers.press(s, listOf(p(40, 40)), null) { null }; k.glide(listOf(p(240, 40)), listOf(2_000)); Thread.sleep(200); k.go(listOf(listOf(p(60, 160))), 100); Thread.sleep(400)
            // 100 毫秒走 120 像素。安卓把移动交给应用前会按速度往前预测最多 8 毫秒，所以收到的最后一点最多超出 9.6 像素；松开时给的是准的
            assertEquals(at[1] + 160f, seen.last().y.toFloat(), 10f); assertEquals(p(60, 160), k.where()[0])
            k.glide(listOf(p(200, 160)), listOf(1_500)); Thread.sleep(3_600); assertEquals(null, k.over); until("released when idle", 5_000) { k.over != null }; Thread.sleep(200); assertEquals(listOf(0, 1), acts())
        } finally { HeldFingers.letGo("测试结束"); inst.runOnMainSync { wm.removeViewImmediate(pad.get()) } }
    }

    /** 插件里：收下路线后照样拿得到画面；换应用就松开。 */
    @Test fun aPluginKeepsSeeingTheScreenWhileItsFingerGlides() {
        val (w, h) = LiveScreen.size(ctx); val had = prefs.getBoolean("allow_touch", false); val p = plugin(PluginPermission.SCREEN)
        try {
            prefs.edit().putBoolean("allow_touch", true).commit(); level(p, CageRecord(Level.T)); paint(Color.RED)
            val code = "const cam = await watch()\nawait cam.next()\nconst h = await hold(${w / 2}, ${h * 2 / 3})\nlet worst = 0, sum = 0, n = 0, frames = 0\nconst t0 = Date.now()\nwhile (Date.now() - t0 < 3000) {\n  const a = Date.now()\n  const at = await h.glide([[${w / 2} + 40 * (n % 2), ${h * 2 / 3}, 100], [${w / 2}, ${h * 2 / 3}, 1000]])\n  const ms = Date.now() - a; sum += ms; n++; worst = Math.max(worst, ms)\n  if (!(at.x >= ${w / 2 - 2} && at.x <= ${w / 2 + 42})) throw new Error('at ' + JSON.stringify(at))\n  await cam.next(); frames++\n}\nprint(JSON.stringify({ n, average: sum / n, worst, frames }))\nprint(JSON.stringify(await h.cost()))\nfor (const bad of [[[1, 1]], [[1, 1, 50], [2, 2, 50]], [[1, 1, 2001]]]) try { await h.glide(bad); print('no error') } catch (e) { print('error') }\nprint('gliding')\ntry { while (true) { await h.glide([[${w / 2} + 30, ${h * 2 / 3}, 500], [${w / 2}, ${h * 2 / 3}, 1000]]); await sleep(0.05) } } catch (e) { print(e.message) }"
            val end = start(p, code); until("gliding", 60_000) { "gliding" in lines() || con().result != null }; val out = lines(); android.util.Log.i("FdsLive", "NOTICE glide in a plugin: ${out.filter { it.startsWith("{") }}")
            assertEquals("$out", 3, out.count { it == "error" }); assertTrue("$out", Regex("\"frames\":(\\d+)").find(out.first { it.startsWith("{") })!!.groupValues[1].toInt() > 5)
            sh("am start -W -a android.settings.SETTINGS"); assertEquals("插件运行完成", end()); assertTrue("${lines()}", lines().last().contains("手指已松开")); assertNull(HeldFingers.now)
        } finally { prefs.edit().putBoolean("allow_touch", had).commit() }
    }

    /** 验收 2、3：插件在别的应用里按住；点停止、换应用都会松开，之后的移动报错。权限不够时按不下去。 */
    @Test fun aPluginHoldsOnlyWhereItMay() {
        val (w, h) = LiveScreen.size(ctx); val had = prefs.getBoolean("allow_touch", false); val p = plugin(PluginPermission.SCREEN); val dialer = other()!!
        val move = "const h = await hold(${w / 2}, ${h / 3})\nprint('down')\n"
        try {
            prefs.edit().putBoolean("allow_touch", true).commit(); level(p, CageRecord(Level.T))
            assertEquals("插件运行完成", start(p, move + "const t = Date.now()\nfor (let i = 0; i < 60; i++) await h.move(${w / 2} + i % 30, ${h / 3}, 25)\nconst ms = (Date.now() - t) / 60 - 25\nawait h.up()\nawait h.up()\nprint(ms)\ntry { await h.move(9, 9) } catch (e) { print(e.message) }")())
            android.util.Log.i("FdsLive", "NOTICE hold in a plugin: extra per move ${lines()[1]} ms"); assertTrue("${lines()}", lines()[1].toDouble() < 120 && lines()[2].contains("手指已松开")); assertNull(HeldFingers.now)
            // 每一种现成的动作都能走完
            assertEquals("${lines()}", "插件运行完成", start(p, "const x = ${w / 2}, y = ${h / 3}\nawait press(x, y, 300)\nawait taps(x, y)\nawait drag(x, y, x + 40, y, 200, 300)\nawait swipeHold(x, y, x + 40, y, 100, 200)\nawait draw([[x, y], [x + 40, y + 20], [x, y + 40]], 300)\nawait pinch(x, y, 60, 160, 200)\nawait rotate(x, y, 60, 45, 200)\nprint('all')")()); assertEquals(listOf("all"), lines())
            dial()
            // 点停止
            val end = start(p, move + "await h.stay(20000)"); until("down") { "down" in lines() && HeldFingers.now != null }; app.runner.stopAll(); until("let go", 2_000) { HeldFingers.now == null }; end()
            // 换应用
            dial(); val gone = start(p, move + "try { while (true) await h.move(${w / 2}, ${h / 3}, 25) } catch (e) { print(e.message) }"); until("down") { "down" in lines() }; Thread.sleep(300)
            sh("am start -W -a android.settings.SETTINGS"); assertEquals("插件运行完成", gone()); assertTrue("${lines()}", lines().last().contains("手指已松开")); assertNull(HeldFingers.now)
            // 禁止的应用、没申请权限
            dial(); level(p, CageRecord(Level.T, bans = setOf(Ban(Ban.ALL, Kind.APP, dialer)))); start(p, move)().let { assertFalse("banned $dialer, in front ${CageRuntime.visibleApps()}: $it ${lines()}", it == "插件运行完成" || "down" in lines()) }
            assertTrue(start(plugin(), move)().contains("未申请「屏幕」权限"))
        } finally { prefs.edit().putBoolean("allow_touch", had).commit() }
    }

    /** 两个插件一起看：系统只有一路画面，各要各的清晰度，一个不看了另一个接着看。 */
    @Test fun twoPluginsWatchTheSameScreen() {
        paint(Color.RED); val at = IntArray(2); until("mark placed") { mark!!.getLocationOnScreen(at); mark!!.isLaidOut && at[1] > 0 }
        val a = plugin(PluginPermission.SCREEN); val b = Plugins.create(ctx, "也看一看").let { q -> Plugins.saveAbout(ctx, q.id) { it.copy(permissions = setOf(PluginPermission.SCREEN)) }; Plugins.get(ctx, q.id)!! }
        assertTrue(prefs.edit().putString("cage_records_v1", JsonObject(listOf(a, b).associate { it.subject to Cage.encode(CageRecord(Level.T)) }).toString()).commit()); listOf(a, b).forEach { Principals.invalidate(it.subject); LiveShare.put(ctx, it.id, true) }
        fun code(scale: Int) = "const cam = await watch({scale: $scale})\nlet n = 0\nwhile (true) { const f = await cam.next(); print((await f.color(${at[0] + 150}, ${at[1] + 100})) + ' ' + f.width + ' ' + n++) }"
        val was = LiveShare.can; val turn = LiveShare.turn; LiveShare.can = { true }; LiveShare.turn = { _, _ -> true }
        try {
            for ((p, k) in listOf(a to 4, b to 2)) { inst.runOnMainSync { assertNull(PluginFloat.run(ctx, p, code(k))) }; until("${p.id} sees red") { PluginConsole.of(p.id).lines.lastOrNull()?.startsWith("#ff0000") == true } }
            fun red(p: Plugins.Plugin, c: String) = PluginConsole.of(p.id).lines.lastOrNull()?.startsWith(c) == true
            until("the first still sees it") { red(a, "#ff0000") }; val w = LiveScreen.size(ctx).first; for (p in listOf(a, b)) assertTrue(PluginConsole.of(p.id).lines.last().split(' ')[1].toInt().let { kotlin.math.abs(it - w) < 6 })
            paint(Color.BLUE); until("both see blue") { red(a, "#0000ff") && red(b, "#0000ff") }
            app.runner.plugins.stop(a.id); until("first stopped") { !app.runner.plugins.has(a.id) }; paint(Color.GREEN); until("the second goes on") { red(b, "#00ff00") }; assertTrue(LiveScreen.busy)
            app.runner.plugins.stop(b.id); until("closed") { !LiveScreen.busy }
        } finally { LiveShare.can = was; LiveShare.turn = turn; app.runner.stopAll() }
    }

    /** 浮窗：在别的应用里用手指启动、停止；智能体的点击启动不了；开着也不影响插件操作下面的应用。 */
    @Test fun aPluginStartsAndStopsFromTheFloatingButtonOverAnotherApp() {
        val (w, h) = LiveScreen.size(ctx); val had = prefs.getBoolean("allow_touch", false)
        val p = plugin(PluginPermission.SCREEN); level(p, CageRecord(Level.T))
        Plugins.saveCode(ctx, p.id, "print('go')\nawait swipe(${w / 2 - 40}, ${h * 3 / 4}, ${w / 2 + 40}, ${h * 3 / 4}, 60)\nprint('swiped')\nwhile (true) await sleep(0.2)")
        fun float() = PluginFloatService.now
        fun touch(x: Float, y: Float) { val t = android.os.SystemClock.uptimeMillis(); for ((a, d) in listOf(0 to 0L, 1 to 60L)) { val e = android.view.MotionEvent.obtain(t, t + d, a, x, y, 0).apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }; assertTrue(ui.injectInputEvent(e, true)); e.recycle(); Thread.sleep(60) } }
        fun views(v: View?): List<View> = if (v == null) emptyList() else listOf(v) + if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
        fun tapText(t: String) { until(t) { views(float()?.root()).any { it is android.widget.TextView && it.text.toString() == t && it.isLaidOut } }; val v = views(float()!!.root()).last { it is android.widget.TextView && it.text.toString() == t }; val at = IntArray(2); v.getLocationOnScreen(at); touch(at[0] + v.width / 2f, at[1] + v.height / 2f) }
        fun dot() = float()!!.bounds()!!.let { it.exactCenterX() to it.exactCenterY() }
        try {
            prefs.edit().putBoolean("allow_touch", true).commit()
            cur = p.id; inst.runOnMainSync { con().lines.clear(); assertNull(PluginFloatService.open(ctx, p.id)) }
            until("float shown") { (float()?.bounds()?.height() ?: 0) > 0 }; Thread.sleep(800)
            // 小窗浮在上面，前面的应用仍然是拨号
            assertTrue("${CageRuntime.visibleApps()}", other() != null)
            // 「运行」在小窗下部：从上到下找，碰到就开始
            val card = float()!!.bounds()!!; assertTrue("$card in $w x $h", card.left >= 0 && card.right <= w && card.bottom <= h)
            touch(card.exactCenterX(), card.bottom - 84 * ctx.resources.displayMetrics.density)
            until("swiped") { "swiped" in lines() }; until("folded") { float()!!.folded && float()!!.bounds()!!.width() < 60 * ctx.resources.displayMetrics.density }
            assertTrue(con().running)
            // 点圆钮展开，再点「停止」
            dot().let { (x, y) -> touch(x, y) }; until("opened") { !float()!!.folded }; Thread.sleep(600); tapText("停止")
            until("stopped") { !con().running && !app.runner.plugins.busy }; assertEquals(PluginSession.STOPPED, con().result)
            // 无障碍发出的点击不算用户点的
            Thread.sleep(800); float()!!.bounds()!!.let { b -> b.exactCenterX() to b.bottom - 84 * ctx.resources.displayMetrics.density }.let { (x, y) -> FdsAccessibilityService.instance!!.swipeBetween(x, y, x + 1, y, 50, exact = true) }; Thread.sleep(1_500); assertFalse(con().running)
            tapText("运行"); until("runs again") { con().running && "swiped" in lines() }; until("folded again") { float()!!.folded }
            // 关掉浮窗，它启动的插件一起停
            // 圆钮拖到屏幕下面就关，不用打开 FDS
            Thread.sleep(500); dot().let { (x, y) -> sh("input swipe ${x.toInt()} ${y.toInt()} ${w / 2} ${h - 60} 900") }
            until("closed") { float() == null && !con().running && !app.runner.plugins.busy }
        } finally { ctx.stopService(android.content.Intent(ctx, PluginFloatService::class.java)); prefs.edit().putBoolean("allow_touch", had).commit() }
    }

    @Test fun nothingIsGivenOnPagesThatAreNotAllowed() {
        paint(Color.RED); val p = plugin(PluginPermission.SCREEN); level(p, CageRecord(Level.T)); val dialer = other()!!
        // 通知栏拉下来时一帧也不给，收起来继续
        val loop = "const cam = await watch()\nawait cam.next()\nprint('first')\nwhile (true) { const f = await cam.next(); print('t ' + f.time) }"
        start(p, loop); until("first frame") { "first" in lines() }
        sh("cmd statusbar expand-notifications"); until("waits") { lines().lastOrNull()?.startsWith("（等着") == true }
        val n = lines().size; Thread.sleep(2_500); assertEquals("${lines().takeLast(5)}", n, lines().size)
        sh("cmd statusbar collapse"); until("goes on") { lines().size > n }
        // 系统设置受保护
        sh("am start -W -a android.settings.SETTINGS"); until("settings are held back") { lines().last().startsWith("（等着") }
        dial(); until("dialer again") { lines().last().startsWith("t ") }
        app.runner.stopAll(); until("stopped") { !app.runner.plugins.busy }; assertNull(LiveDesk.of(p.subject))
        // 没写明要用屏幕；写明了但用户禁止；都不行
        assertTrue(start(plugin(), "await watch()")().contains("未申请「屏幕」权限"))
        level(p, CageRecord(Level.T, bans = setOf(Ban(Ban.ALL, Kind.APP, dialer)))); start(p, loop)().let { assertFalse(it, it == "插件运行完成"); assertFalse("${lines()}", "first" in lines()) }
        level(p, CageRecord(Level.CHAT)); start(p, loop)().let { assertFalse(it, it == "插件运行完成") }
    }
}
