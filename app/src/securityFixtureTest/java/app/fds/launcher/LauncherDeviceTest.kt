package app.fds.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.nsd.NsdManager
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.side.SideScreen
import app.fds.tools.screen.ScreenPrivacy
import app.fds.tools.shizuku.ShizukuShell
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** 内置高级权限：和系统真正的无线调试配对、连接、启动，再执行命令、停止、拒绝冒充。 */
class LauncherDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation(); private val ctx = inst.targetContext; private val ui = inst.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private fun sh(c: String) = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(c)).use { String(it.readBytes()).trim() }
    private fun note(s: String) = Log.i("FdsLive", "NOTICE launcher: $s")
    private fun until(what: String, ms: Long = 20_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!ok()) { assertTrue(what, System.currentTimeMillis() < end); Thread.sleep(200) } }
    @After fun clean() { BuiltInShell.forget(); ui.dropShellPermissionIdentity(); sh("settings put global adb_wifi_enabled 0"); sh("settings delete global ${ShellWire.PROOF}") }

    private fun find(pairing: Boolean): Int? { val got = java.util.concurrent.atomic.AtomicReference<Int?>(); val done = CountDownLatch(1)
        inst.runOnMainSync { PortFinder(ctx.getSystemService(NsdManager::class.java), pairing, 20_000) { got.set(it); done.countDown() }.start() }; done.await(25, TimeUnit.SECONDS); return got.get() }

    /** 系统无线调试接口的编号，各版本不同（安卓 17 就变了）。问不到时用安卓 11–16 的。 */
    private val codes by lazy { val out = sh("app_process -Djava.class.path=${inst.context.packageCodePath}:${ctx.packageCodePath} / app.fds.launcher.AdbCodes"); out.lines().filter { it.startsWith("sig:") }.chunked(4).forEach { note("adb $it") }
        out.lines().mapNotNull { l -> l.split(' ').takeIf { it.size == 2 }?.let { it[0] to (it[1].toIntOrNull() ?: return@mapNotNull null) } }.toMap() }
    private fun adb(name: String, old: Int, args: String = "") = sh("service call adb ${codes[name] ?: old} $args")

    /** 安卓 17 起，允许这个网络要多带一个参数，shell 里不好写：直接在系统的询问窗口里点允许。 */
    private fun trust() { fun find(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? { if (n == null) return null; if (n.isClickable && n.text?.toString().equals("allow", true)) return n; for (k in 0 until n.childCount) find(n.getChild(k))?.let { return it }; return null }
        var seen = ""; val end = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < end) { ui.clearCache(); val r = ui.rootInActiveWindow; seen = "${r?.packageName}"; if (seen == "com.android.systemui") find(r)?.let { note("allow tapped: ${it.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)}"); return }; Thread.sleep(300) }
        note("no question from the system, front is $seen") }

    /** 让系统打开配对，拿到它显示的六位码和端口。 */
    private fun window(): Pair<String, Int> {
        var code = ""; var port = 0; val both = CountDownLatch(2)
        val r = object : BroadcastReceiver() { override fun onReceive(c: Context?, i: Intent) {
            i.getStringExtra("pairing_code")?.takeIf { code.isEmpty() }?.let { code = it; both.countDown() }
            i.getIntExtra("adb_port", 0).takeIf { it > 0 && port == 0 }?.let { port = it; both.countDown() } } }
        ui.adoptShellPermissionIdentity()
        ctx.registerReceiver(r, IntentFilter("com.android.server.adb.WIRELESS_DEBUG_PAIRING_RESULT"), null, null, Context.RECEIVER_EXPORTED)
        try { note("pairing window: " + adb("enablePairingByPairingCode", 8).take(60)); assertTrue("code=${code.length} port=$port", both.await(20, TimeUnit.SECONDS)) } finally { ctx.unregisterReceiver(r); ui.dropShellPermissionIdentity() }
        return code to port
    }

    /** 智能体自己的屏幕：在里面开应用、看、点、返回，用户的屏幕不动；收掉、断开以后不会悄悄落到用户的屏幕上。 */
    private fun ownScreen() {
        val me = "local:side-test"; val a11y = app.fds.tools.screen.FdsAccessibilityService::class.java.name
        fun s() = app.fds.tools.screen.FdsAccessibilityService.instance!!
        fun front() = s().rootInActiveWindow?.packageName?.toString()
        fun <T> own(block: () -> T): T = SideScreen.within(me) { ScreenPrivacy.underCage(true, block) }
        fun args(vararg p: Pair<String, Any>) = buildJsonObject { p.forEach { (k, v) -> if (v is Int) put(k, v) else put(k, v.toString()) } }
        fun dump(what: String) = note("$what: " + sh("dumpsys activity activities").lines().filter { "Display #" in it || "ResumedActivity" in it }.joinToString(" / ") { it.trim() }.take(900))
        sh("settings put secure enabled_accessibility_services ${ctx.packageName}/$a11y"); sh("settings put secure accessibility_enabled 1"); sh("wm dismiss-keyguard")
        try {
            until("accessibility", 40_000) { app.fds.tools.screen.FdsAccessibilityService.instance?.rootInActiveWindow != null }
            sh("am start -W -a android.intent.action.DIAL -d tel:1"); until("dialer") { front()?.contains("dialer") == true }; val dialer = front()!!
            val apps = ctx.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0).map { it.activityInfo.packageName }.distinct(); note("apps $apps")
            val pkg = listOf("com.google.android.deskclock", "com.android.deskclock", "com.google.android.contacts", "com.android.contacts").first { it in apps }

            val t = System.nanoTime(); val side = SideScreen.open(ctx, me, "测试"); note("own screen ${side.id} in ${(System.nanoTime() - t) / 1_000_000} ms, ${side.metrics.widthPixels}x${side.metrics.heightPixels}")
            assertTrue(side.id != 0); assertEquals(side, SideScreen.open(ctx, me, "测试"))
            val opened = own { app.fds.tools.device.OpenAppTool(ctx).execute(args("package" to pkg)) }; note("open: $opened"); dump("after open")
            until("the app is on its own screen") { own { front() } == pkg }; assertEquals("用户的屏幕没有动", dialer, front())
            assertEquals(setOf(pkg), own { app.fds.CageRuntime.visibleApps() }); assertEquals(setOf(dialer), app.fds.CageRuntime.visibleApps())

            var read = own { app.fds.tools.screen.ReadScreenTool().execute(args()) }; note("read: " + read.toString().take(500)); assertEquals(pkg, read["package"]!!.jsonPrimitive.content)
            val shot = own { app.fds.tools.screen.ScreenOcr.capture(s()) }; note("shot ${shot?.width}x${shot?.height} colours " + shot?.let { b -> (0 until 200).map { b.getPixel(it * 7 % b.width, it * 37 % b.height) }.distinct().size }); assertEquals(side.metrics.widthPixels, shot?.width)
            val n = System.nanoTime(); repeat(5) { BuiltInShell.frame(side.id, 70) }; note("one frame ${(System.nanoTime() - n) / 5_000_000} ms")

            // 点它屏幕上的东西，同时用户的手在自己的屏幕上一直按着划
            val tabs = listOf("Timer", "Stopwatch", "Clock").filter { w -> read["texts"].toString().contains(w) }; val hand = Thread { sh("input swipe 300 900 360 960 4000") }.apply { start() }; Thread.sleep(700)
            val b = System.nanoTime(); val tap = own { if (tabs.isEmpty()) app.fds.tools.screen.TapTool().execute(args("element" to 0)) else app.fds.tools.screen.TapTool().execute(args("text" to tabs[0])) }
            note("tap while the hand is down ${(System.nanoTime() - b) / 1_000_000} ms: ${tap.toString().take(400)}"); assertTrue("hand is still down", hand.isAlive); hand.join()
            assertEquals(dialer, front()); assertFalse(own { app.fds.tools.screen.HandWatch.busy() })
            note("focused on the user's screen: " + sh("dumpsys window displays").lines().filter { "mCurrentFocus" in it || "mFocusedApp" in it || "mDisplayId" in it }.joinToString(" / ") { it.trim() }.take(700))

            // 每日任务的点法：只按唯一的文字，不滑动、不用坐标。真实应用的按钮文字常在里层
            val other = tabs.getOrNull(1)
            if (other != null) { val scoped = own { app.fds.core.execution.ScopedResourceContext.withScope(screenAllowed = { it == pkg }) { app.fds.tools.screen.TapTool().execute(args("text" to other)) } }
                note("scoped tap on $other: $scoped"); assertEquals("scoped_node", scoped["method"]!!.jsonPrimitive.content); assertEquals(dialer, front()) } else note("scoped tap: only tabs $tabs")
            assertTrue(SideScreen.userHas(dialer)); assertFalse(SideScreen.userHas(pkg))

            val taken = runCatching { own { app.fds.tools.device.OpenAppTool(ctx).execute(args("package" to dialer)) } }.exceptionOrNull(); assertTrue("$taken", "用户正在使用" in taken?.message.orEmpty())
            assertTrue("$taken", runCatching { own { app.fds.tools.device.OpenAppTool(ctx).execute(args("package" to "com.android.settings")) } }.isFailure || dialer == front())
            // 设置不在名单里，FDS 会问用户；整套测试一起跑时弹得出整页。没人回答就拒绝，页面要自己收掉，用户的应用回到前面
            dump("after asking for settings"); until("the question went away: ${front()}", 10_000) { front() == dialer }
            assertTrue(runCatching { own { app.fds.tools.device.NavTool().execute(args("action" to "home")) } }.isFailure); assertEquals(dialer, front())
            note("back: " + own { app.fds.tools.screen.BackTool().execute(args()) }.toString().take(200)); assertEquals(dialer, front())

            // 用户自己伸手
            SideScreen.byUser(side, 300, 900, 300, 900, 50); assertEquals(dialer, front())

            SideScreen.close(me); assertEquals(null, SideScreen.lost(ctx, me, "screen.read")); until("the screen is gone") { ctx.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(side.id) == null }
            dump("after close"); until("the user's app is still in front") { front() == dialer }

            // 用户关掉、服务停掉：先说清楚一次；中途没了的那一步什么也点不到
            val again = SideScreen.open(ctx, me, "测试"); SideScreen.within(me) { SideScreen.close(me, "用户已关闭独立屏幕"); Thread.sleep(500)
                assertEquals(again, SideScreen.current()); assertEquals(null, s().rootInActiveWindow); assertFalse(runCatching { s().tapAt(300, 300, 60, true) }.getOrDefault(false)); assertTrue("用户已关闭" in SideScreen.lost(ctx, me, "screen.tap").orEmpty()) }
            assertTrue("用户已关闭" in SideScreen.lost(ctx, me, "screen.tap").orEmpty()); assertEquals(null, SideScreen.lost(ctx, me, "screen.tap")); assertEquals(dialer, front())
        } finally { SideScreen.close(me); sh("settings put secure enabled_accessibility_services null"); sh("settings put secure accessibility_enabled 0") }
    }

    /** 真的从触摸屏来的手指（模拟器里用 root 往触摸屏设备里写），和插件的手指同时在一个窗口里：感知、合流、叫停、微调、归还。 */
    private fun twoHands() {
        val s0 = app.fds.tools.screen.FdsAccessibilityService::class.java.name; val wm = ctx.getSystemService(android.view.WindowManager::class.java)
        val rooted = "uid=0" in sh("su 0 id"); val panels = TouchMath.panels(sh("getevent -pl")); note("touch: root $rooted panels $panels"); assertTrue("root $rooted panels $panels " + sh("getevent -pl").replace(Regex("\\s+"), " ").take(1200), rooted && panels.isNotEmpty())
        class Seen(val act: Int, val at: List<Triple<Int, Int, Int>>, val dev: Int)
        val seen = java.util.Collections.synchronizedList(ArrayList<Seen>()); val hands = java.util.Collections.synchronizedList(ArrayList<TouchLink.Hand>()); val at = IntArray(2); var pad: android.view.View? = null
        val P = app.fds.tools.screen.Strokes::P; fun s() = app.fds.tools.screen.FdsAccessibilityService.instance!!
        sh("settings put secure enabled_accessibility_services ${ctx.packageName}/$s0"); sh("settings put secure accessibility_enabled 1"); sh("appops set ${ctx.packageName} SYSTEM_ALERT_WINDOW allow")
        try {
            until("accessibility", 40_000) { app.fds.tools.screen.FdsAccessibilityService.instance?.rootInActiveWindow != null }
            inst.runOnMainSync { pad = android.view.View(ctx).apply { setOnTouchListener { _, e -> seen.add(Seen(e.actionMasked, (0 until e.pointerCount).map { Triple(e.getPointerId(it), e.getX(it).toInt(), e.getY(it).toInt()) }, e.deviceId)); true } }
                wm.addView(pad, android.view.WindowManager.LayoutParams(-1, 500, android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, android.graphics.PixelFormat.OPAQUE)) }
            until("pad") { pad!!.getLocationOnScreen(at); pad!!.isLaidOut }; Thread.sleep(800)
            // 哪一块对着主屏幕：挨个按一下，看谁有反应
            val m = android.util.DisplayMetrics(); @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
            val hx = at[0] + m.widthPixels / 5; val px = at[0] + m.widthPixels * 3 / 4; val y = at[1] + 100
            fun raw(p: TouchMath.Panel, x: Int, y: Int) = (p.x0 + x.toLong() * (p.x1 - p.x0 + 1) / m.widthPixels) to (p.y0 + y.toLong() * (p.y1 - p.y0 + 1) / m.heightPixels)
            fun ev(p: TouchMath.Panel, vararg e: Pair<Int, Long>) = (e.map { (c, v) -> if (c == 0x14a) "sendevent ${p.path} 1 330 $v" else "sendevent ${p.path} 3 $c $v" } + "sendevent ${p.path} 0 0 0").joinToString("; ").let { val f = "/data/local/tmp/fds_ev.sh"; ParcelFileDescriptor.AutoCloseOutputStream(ui.executeShellCommandRw("sh -c cat>$f")[1]).use { o -> o.write(it.toByteArray()) }; Thread.sleep(80); sh("su 0 sh $f") }
            fun down(p: TouchMath.Panel, x: Int, y: Int) = raw(p, x, y).let { (a, b) -> ev(p, 0x2f to 0L, 0x39 to 5L, 0x35 to a, 0x36 to b, 0x3a to 1000L, 0x30 to 10L, 0x14a to 1L) }
            fun move(p: TouchMath.Panel, x: Int, y: Int) = raw(p, x, y).let { (a, b) -> ev(p, 0x35 to a, 0x36 to b) }
            fun up(p: TouchMath.Panel) = ev(p, 0x3a to 0L, 0x39 to 4294967295L, 0x14a to 0L)
            val panel = panels.firstOrNull { p -> seen.clear(); down(p, hx, y); Thread.sleep(300); up(p); Thread.sleep(300); note("touch: ${p.path} -> ${seen.size} events ${seen.firstOrNull()?.at}"); seen.isNotEmpty() }
            if (panel == null) throw AssertionError("no panel reaches the screen: " + sh("su 0 sh /data/local/tmp/fds_ev.sh") + sh("cat /data/local/tmp/fds_ev.sh") + " / " + sh("getevent -pl ${panels[0].path}").replace(Regex("\\s+"), " ").take(900))

            // 只发真实触摸、不接手：用来分清是谁影响了后面的测试
            if (InstrumentationRegistry.getArguments().getString("touch") == "probe") return
            TouchLink.start(ctx, this); TouchLink.onHand = { hands.add(it) }; Thread.sleep(300); seen.clear()
            down(panel, hx + 20, y + 30); until("felt", 5_000) { hands.any { it.kind == 0 } }; val h0 = hands.first { it.kind == 0 }; note("touch: felt at ${h0.x},${h0.y}, wanted ${hx + 20},${y + 30}")
            assertTrue(kotlin.math.abs(h0.x - hx - 20) <= 3 && kotlin.math.abs(h0.y - y - 30) <= 3); assertEquals("只看不接手", 1, seen.count { it.act == 0 })
            // 手还按着：先不接，等它离开
            TouchLink.join(true); Thread.sleep(400); assertFalse(TouchLink.joined); up(panel); until("up felt", 5_000) { hands.any { it.kind == 1 } }; until("joined: ${TouchLink.why}", 5_000) { TouchLink.joined }; Thread.sleep(200); seen.clear()

            // 用户的手经过转发照样到；插件的手指在旁边画，谁也不打断谁
            down(panel, hx, y); until("hand arrives", 5_000) { seen.isNotEmpty() }; note("touch: through us ${seen[0].at} device ${seen[0].dev}")
            val f = app.fds.tools.screen.HeldFingers.press(s(), listOf(P(px, y)), null) { null }; f.glide(listOf(P(px, y + 350)), listOf(6_000))
            for (n in 1..5) { move(panel, hx + n * 10, y); }; Thread.sleep(300)
            assertEquals("只有一次按下、一次第二指按下，没有取消", listOf(0, 5), seen.toList().map { it.act }.filter { it != 2 }); assertTrue(seen.any { it.at.size == 2 && it.at[0].second > hx - at[0] + 5 && it.at[1].third > 110 })
            // 叫停：停在半路，还按着
            val t = System.nanoTime(); val stop = f.cancel().single(); val took = (System.nanoTime() - t) / 1e6; Thread.sleep(150); val n0 = seen.size; Thread.sleep(200); note("touch: cancel took ${"%.1f".format(took)} ms at $stop"); assertTrue("$took", took < 60); assertEquals("停住以后不再动", n0, seen.size); assertEquals(null, f.over)
            f.moveBy(-60, 0, 40) { it }; Thread.sleep(200); assertEquals(stop.x - 60, f.where()[0].x)
            // 用户的手先离开，插件的手指还在；再点一下别处也不打断
            up(panel); Thread.sleep(200); assertEquals(6, seen.toList().last { it.act != 2 }.act); down(panel, hx, y + 50); up(panel); Thread.sleep(200); assertEquals(null, f.over); f.release(); Thread.sleep(200); assertEquals(1, seen.last().act); assertFalse(seen.any { it.act == 3 })
            // 用户的手按着，插件两组手指各走各的
            seen.clear(); down(panel, hx, y); val a = app.fds.tools.screen.HeldFingers.press(s(), listOf(P(px, y)), null) { null }; val b = app.fds.tools.screen.HeldFingers.press(s(), listOf(P(px, y + 200)), null) { null }
            a.glide(listOf(P(px - 60, y)), listOf(400)); b.glide(listOf(P(px + 40, y + 200)), listOf(400)); Thread.sleep(700); assertEquals(3, seen.last().at.size); assertEquals(P(px - 60, y), a.where()[0]); assertEquals(P(px + 40, y + 200), b.where()[0])
            a.release(); Thread.sleep(100); assertEquals(null, b.over); assertEquals(2, seen.last { it.act == 6 }.at.size - 1); b.release(); up(panel); Thread.sleep(200); assertEquals(listOf(0, 5, 5, 6, 6, 1), seen.toList().map { it.act }.filter { it != 2 })
            // 普通的点击也走这条线
            seen.clear(); down(panel, hx, y); Thread.sleep(150); assertTrue(s().tapAt(px, y, 60)); up(panel); Thread.sleep(300); assertEquals(listOf(0, 5, 6, 1), seen.toList().map { it.act }.filter { it != 2 })
            // 还回去以后，触摸屏直接归系统
            TouchLink.join(false); until("given back", 5_000) { !TouchLink.joined }; Thread.sleep(300); seen.clear(); down(panel, hx, y); up(panel); until("native again", 5_000) { seen.size >= 2 }; note("touch: native again device ${seen[0].dev}"); assertTrue(seen[0].dev > 0)
            // FDS 突然没了：触摸屏自己回来
            TouchLink.join(true); until("joined again", 5_000) { TouchLink.joined }; TouchLink.quit(this); Thread.sleep(800); seen.clear(); down(panel, hx, y); up(panel); until("native after a drop", 5_000) { seen.isNotEmpty() }; assertTrue(seen[0].dev > 0)
        } finally { app.fds.tools.screen.HeldFingers.letGo("测试结束"); TouchLink.quit(this); inst.runOnMainSync { pad?.takeIf { it.isAttachedToWindow }?.let { wm.removeViewImmediate(it) } }; sh("settings put secure enabled_accessibility_services null"); sh("settings put secure accessibility_enabled 0") }
    }

    /** 荣耀、华为那种触摸屏（Type A，没有 ABS_MT_SLOT）：用系统自带的 uinput 造一块一样的，真人两根、插件两根在一个独立的窗口里同时操作。 */
    private fun framedScreen() {
        val name = app.fds.tools.screen.FdsAccessibilityService::class.java.name; val wm = ctx.getSystemService(android.view.WindowManager::class.java); val m = android.util.DisplayMetrics(); @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m); val w = m.widthPixels; val h = m.heightPixels
        class Seen(val act: Int, val who: Int, val at: Map<Int, Pair<Int, Int>>, val dev: Int)
        val seen = java.util.Collections.synchronizedList(ArrayList<Seen>()); val hands = java.util.Collections.synchronizedList(ArrayList<TouchLink.Hand>()); var pad: android.view.View? = null; val at = IntArray(2); val P = app.fds.tools.screen.Strokes::P; fun s() = app.fds.tools.screen.FdsAccessibilityService.instance!!
        sh("settings put secure enabled_accessibility_services ${ctx.packageName}/$name"); sh("settings put secure accessibility_enabled 1"); sh("appops set ${ctx.packageName} SYSTEM_ALERT_WINDOW allow")
        val pipe = ui.executeShellCommandRw("uinput -"); val put = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]); fun say(x: String) { put.write((x + "\n").toByteArray()); put.flush() }
        try {
            fun abs(code: Int, max: Int) = """{"code":$code,"info":{"value":0,"minimum":0,"maximum":$max,"fuzz":0,"flat":0,"resolution":0}}"""
            say("""{"id":1,"command":"register","name":"input_mt_wrapper","vid":1,"pid":2,"bus":"usb","configuration":[{"type":100,"data":[1,3]},{"type":101,"data":[330]},{"type":103,"data":[53,54,57,58]},{"type":110,"data":[1]}],"abs_info":[${abs(53, w - 1)},${abs(54, h - 1)},${abs(57, 9)},${abs(58, 100)}]}""")
            until("a screen without slots", 10_000) { "input_mt_wrapper" in sh("getevent -pl") }; val p = TouchMath.panels(sh("getevent -pl")).filter { it.way != TouchMath.Way.SLOTS }; note("frames: $p"); assertEquals(TouchMath.Way.FRAMES_ID, p.single().way)
            until("accessibility", 40_000) { app.fds.tools.screen.FdsAccessibilityService.instance?.rootInActiveWindow != null }
            inst.runOnMainSync { pad = android.view.View(ctx).apply { setOnTouchListener { _, e -> val l = (0 until e.pointerCount).associate { e.getPointerId(it) to (e.getX(it).toInt() to e.getY(it).toInt()) }; seen.add(Seen(e.actionMasked, e.getPointerId(e.actionIndex), l, e.deviceId)); true } }
                wm.addView(pad, android.view.WindowManager.LayoutParams(-1, 500, android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, android.graphics.PixelFormat.OPAQUE)) }
            until("pad") { pad!!.getLocationOnScreen(at); pad!!.isLaidOut }; Thread.sleep(1500)
            var pressed = false
            /** 一帧：编号、窗口里的横竖。一根都没有就是全部抬起，写法照荣耀的驱动。 */
            fun hand(vararg f: Triple<Int, Int, Int>) { val e = ArrayList<Int>(); for ((id, x, y) in f) e.addAll(listOf(3, 53, x + at[0], 3, 54, y + at[1], 3, 58, 40, 3, 57, id, 0, 2, 0)); if (f.isEmpty()) e.addAll(listOf(0, 2, 0)); if (f.isEmpty() == pressed) { pressed = f.isNotEmpty(); e.addAll(listOf(1, 330, if (pressed) 1 else 0)) }
                e.addAll(listOf(0, 0, 0)); say("""{"id":1,"command":"inject","events":[${e.joinToString(",")}]}"""); Thread.sleep(40) }
            hand(Triple(0, 60, 60)); hand(); until("the system reads it itself", 5_000) { seen.any { it.act == 1 } }; assertEquals(60, seen.first().at.values.first().first)

            val can = TouchLink.can(); note("frames: ${can.protocol} ${can.device} ${can.most} id ${can.byId} together ${can.concurrent} ${can.why}"); assertTrue(can.observe && can.concurrent && can.protocol.isNotEmpty())
            TouchLink.start(ctx, this); TouchLink.onHand = { hands.add(it) }; Thread.sleep(300); seen.clear()
            // 手还按着：先不接，等它离开
            hand(Triple(0, 60, 60)); until("felt", 5_000) { hands.any { it.kind == 0 && kotlin.math.abs(it.x - 60 - at[0]) <= 2 } }; TouchLink.join(true); Thread.sleep(400); assertFalse(TouchLink.joined); hand(); until("joined: ${TouchLink.why}", 5_000) { TouchLink.joined }; Thread.sleep(200); seen.clear(); hands.clear()

            // 移动中的位置，安卓会按时间插算，差几个像素
            val x1 = w / 6; val x2 = w / 3; val x3 = w * 3 / 5; val x4 = w * 4 / 5; fun near(a: Pair<Int, Int>?, x: Int, y: Int) = a != null && kotlin.math.abs(a.first - x) <= 5 && kotlin.math.abs(a.second - y) <= 5
            hand(Triple(0, x1, 100)); val f = app.fds.tools.screen.HeldFingers.press(s(), listOf(P(x3 + at[0], 100 + at[1]), P(x4 + at[0], 100 + at[1])), null) { null }; hand(Triple(0, x1, 100), Triple(1, x2, 100)); until("four fingers", 3_000) { seen.lastOrNull()?.at?.size == 4 }
            val first = seen.last().at; val a = first.entries.single { near(it.value, x1, 100) }.key; val b = first.entries.single { near(it.value, x2, 100) }.key; val mine = first.keys - a - b
            // 插件的两根往下走，真人的两根同时交叉
            val go = Thread { f.go(listOf(listOf(P(x3 + at[0], 300 + at[1]), P(x4 + at[0], 300 + at[1]))), 600) }.apply { start() }; for (n in 1..12) hand(Triple(1, x2 + (x1 - x2) * n / 12, 100 + n), Triple(0, x1 + (x2 - x1) * n / 12, 100 + n))
            go.join(5_000); Thread.sleep(200); seen.last().at.let { note("frames: crossed $it, $a and $b are the hand"); assertEquals(4, it.size); assertTrue(near(it[a], x2, 112) && near(it[b], x1, 112)); assertTrue(mine.all { k -> it.getValue(k).second > 290 }) }
            // 先按下的先抬起，其余三根都不受影响；再按回来
            hand(Triple(1, x1, 112)); until("one hand finger up", 3_000) { seen.last().at.size == 4 && seen.last().act == 6 || seen.last().at.size == 3 }; assertEquals(a, seen.last { it.act == 6 }.who); hand(Triple(1, x1, 130)); until("three left", 3_000) { near(seen.last().at[b], x1, 130) && seen.last().at.size == 3 }; assertEquals(null, f.over)
            hand(Triple(1, x1, 130), Triple(0, x2, 60)); until("back again", 3_000) { seen.last().at.size == 4 }
            // 插件先松手，真人的两根还在；最后真人松手
            f.release(); hand(Triple(1, x1, 140), Triple(0, x2, 70)); until("only the hand", 3_000) { seen.last().at.size == 2 && near(seen.last().at[b], x1, 140) }; hand(); until("all up", 3_000) { seen.last().act == 1 }
            assertEquals("没有取消", 0, seen.count { it.act == 3 }); assertEquals(1, seen.count { it.act == 0 }); assertEquals(4, seen.count { it.act == 5 }); assertEquals(4, seen.count { it.act == 6 }); assertEquals(3, hands.count { it.kind == 0 }); assertEquals(3, hands.count { it.kind == 1 })
            // 还回去；FDS 突然断开也还回去
            TouchLink.join(false); until("given back", 5_000) { !TouchLink.joined }; Thread.sleep(300); seen.clear(); hand(Triple(0, 60, 60)); hand(); until("native again", 5_000) { seen.any { it.act == 1 } }; assertTrue(seen[0].dev > 0)
            TouchLink.join(true); until("joined again", 5_000) { TouchLink.joined }; val left = System.nanoTime(); TouchLink.quit(this); seen.clear()
            // 模拟器有十来块触摸屏，要挨个还，这一块排在最后
            until("native after a drop", 5_000) { hand(Triple(0, 60, 60)); hand(); seen.any { it.act == 1 && it.dev > 0 } }; note("frames: native ${(System.nanoTime() - left) / 1_000_000} ms after a drop")
            // 触摸屏自己没了：线断开，不留着半条
            TouchLink.start(ctx, this); put.close(); until("the link ends with the screen", 5_000) { !TouchLink.open || TouchLink.why.isNotEmpty() }; note("frames: gone -> ${TouchLink.why}")
        } finally { try { put.close() } catch (_: Exception) { }; app.fds.tools.screen.HeldFingers.letGo("测试结束"); TouchLink.quit(this); inst.runOnMainSync { pad?.takeIf { it.isAttachedToWindow }?.let { wm.removeViewImmediate(it) } }; sh("settings put secure enabled_accessibility_services null"); sh("settings put secure accessibility_enabled 0") }
    }

    @Test fun aBrowserOnAScreenNobodySees() = app.fds.browse.BrowserCheck.run(ctx, { inst.runOnMainSync(it) }) { note(it) }
    @Test fun aBoxFromAnotherSiteInsideThePage() = app.fds.browse.BrowserCheck.boxes(ctx, { inst.runOnMainSync(it) }) { note(it) }
    @Test fun aButtonThatMovesOrGetsCovered() = app.fds.browse.BrowserCheck.moves(ctx, { inst.runOnMainSync(it) }) { note(it) }
    @Test fun aBrowserThatTakesAndGivesFiles() = app.fds.browse.BrowserCheck.files(ctx, { inst.runOnMainSync(it) }) { note(it) }
    @Test fun aPinnedPageComesBack() { sh("pm grant ${ctx.packageName} android.permission.POST_NOTIFICATIONS"); app.fds.browse.BrowserCheck.pinned(ctx, { inst.runOnMainSync(it) }) { note(it) } }
    @Test fun theUsersFingerPicksFromAList() { sh("wm dismiss-keyguard"); sh("settings put global hide_error_dialogs 1"); app.fds.browse.BrowserCheck.picks(ctx, ui, { inst.runOnMainSync(it) }) { note(it) } }
    @Test fun theUserReallySeesThePage() { sh("settings put secure show_ime_with_hard_keyboard 1"); sh("settings put secure stylus_handwriting_enabled 0"); sh("wm dismiss-keyguard"); sh("settings put global hide_error_dialogs 1"); app.fds.browse.BrowserCheck.eyes(ctx, ui, { inst.runOnMainSync(it) }) { note(it) } }

    @Test fun pairsStartsRunsAndStopsWithTheSystemsOwnWirelessDebugging() {
        assumeTrue(BuiltInShell.supported); BuiltInShell.init(ctx); BuiltInShell.forget(); assertEquals(BuiltInShell.State.UNPAIRED, BuiltInShell.state())
        sh("svc wifi enable"); until("wifi", 40_000) { "is connected to" in sh("cmd wifi status") }
        val bssid = Regex("BSSID: ([0-9a-f:]{17})").find(sh("cmd wifi status"))?.groupValues?.get(1); note("wifi $bssid")
        sh("settings put global adb_wifi_enabled 1"); Thread.sleep(1_500); if (android.os.Build.VERSION.SDK_INT < 37) adb("allowWirelessDebugging", 4, "i32 1 s16 $bssid") else trust(); Thread.sleep(500); sh("settings put global adb_wifi_enabled 1")
        var wifi = 0; note("supported ${adb("isAdbWifiSupported", 12)} enabled ${sh("settings get global adb_wifi_enabled")} server '${sh("getprop persist.adb.tls_server.enable")}' port '${sh("getprop service.adb.tls.port")}' asked ${adb("getAdbWirelessPort", 10)}")
        // 端口属性不一定让 shell 读，问系统服务
        until("wireless debugging is on", 60_000) { wifi = Regex("Parcel\\(00000000 ([0-9a-f]{8})").find(adb("getAdbWirelessPort", 10))?.groupValues?.get(1)?.toLong(16)?.toInt() ?: 0; if (wifi !in 1024..65535) wifi = find(false) ?: 0; wifi in 1024..65535 }
        note("connect port ok, found by broadcast: ${find(false) == wifi}")

        // 没配对过：系统不认；码不对：配不上
        // 模拟器的系统可能不核对钥匙（ro.adb.secure=0），那时陌生的钥匙也能连
        val strict = sh("getprop ro.adb.secure") == "1"; note("system checks keys: $strict")
        val stranger = runCatching { AdbLink.run(AdbIdentity.create(), wifi, "id", ByteArray(0)) }.exceptionOrNull(); if (strict) assertTrue("$stranger", stranger is AdbLink.NotPaired) else assertEquals(null, stranger)
        val (one, p1) = window(); val wrong = (if (one[0] == '9') "1" else "9") + one.drop(1)
        val bad = runCatching { BuiltInShell.pair(p1, wrong.toCharArray()) }.exceptionOrNull(); assertTrue("$bad", bad is AdbLink.WrongCode); assertEquals(BuiltInShell.State.UNPAIRED, BuiltInShell.state())
        adb("disablePairing", 11); Thread.sleep(1_000)

        val (code, p2) = window(); note("pairing port found by broadcast: ${find(true) == p2}")
        val chars = code.toCharArray(); BuiltInShell.pair(p2, chars); assertTrue(chars.all { it == '\u0000' }); assertEquals(BuiltInShell.State.OFF, BuiltInShell.state()); note("paired")
        val t = System.nanoTime(); try { BuiltInShell.start(wifi) } catch (e: java.io.IOException) {
            note("running: " + sh("ps -A -o USER,PID,PPID,ARGS").lines().filter { "launcher.Shell" in it || "fds_launcher" in it || "app_process" in it }.joinToString(" / "))
            val by = "CLASSPATH=${ctx.applicationInfo.sourceDir} FDS_T=QUFB timeout 4 /system/bin/app_process /system/bin ${ShellMain::class.java.name} 9 2>&1; echo end \$?; ls -lZ ${ctx.applicationInfo.sourceDir} 2>&1; id"
            note("by hand: " + runCatching { AdbLink.run(AdbIdentity.create(), wifi, by, ByteArray(0)) }.toString().replace('\n', ' ').take(900)); throw e
        }; note("started in ${(System.nanoTime() - t) / 1_000_000} ms"); assertEquals(BuiltInShell.State.READY, BuiltInShell.state())

        assertEquals(0 to "2000", BuiltInShell.run("id -u").let { it.first to it.second.trim() }); assertTrue(ShizukuShell.ready())
        assertEquals(3, BuiltInShell.run("echo '中文 '\"'\"; exit 3").also { assertEquals("中文 '", it.second.trim()) }.first)
        assertEquals(124, BuiltInShell.run("sleep 30", 500).first)
        val long = BuiltInShell.run("seq 1 200000"); assertEquals(ShellMain.MAX, long.second.length); assertEquals(0 to "still here", ShizukuShell.run("echo still here"))
        val n = System.nanoTime(); repeat(50) { BuiltInShell.run("true") }; note("one command ${(System.nanoTime() - n) / 50_000_000} ms")
        assertEquals("null", sh("settings get global ${ShellWire.PROOF}")); assertFalse("the key must not be on a command line", Regex("[A-Za-z0-9+/]{43}=").containsMatchIn(sh("ps -A -o ARGS")))

        // 系统命令执行器：只认登记过的写法，改动能还原，碰不到 FDS 自己
        fun tool(changes: Boolean, c: String) = runCatching { app.fds.tools.shizuku.SystemRunTool(ctx, changes).execute(kotlinx.serialization.json.JsonObject(mapOf("command" to kotlinx.serialization.json.JsonPrimitive(c)))).getValue("text").toString() }
        assertTrue(tool(false, "dumpsys battery").getOrThrow().contains("level")); for (x in app.fds.core.command.SystemCommand.samples(ctx.packageName.let { "com.android.camera2" })) note("look $x: " + tool(false, x).fold({ "ok ${it.length}" }, { it.message?.take(80) }))
        val night = BuiltInShell.run("cmd uimode night").second; val to = if ("yes" in night) "no" else "yes"
        tool(true, "cmd uimode night $to").getOrThrow(); assertTrue(to in BuiltInShell.run("cmd uimode night").second)
        tool(true, "settings put system fds_probe 7").onSuccess { assertEquals("7", sh("settings get system fds_probe")) }.onFailure { note("settings put: ${it.message}") }
        note("undo: " + app.fds.tools.shizuku.RootUndo.restoreAll(ctx)); assertEquals(night, BuiltInShell.run("cmd uimode night").second); assertEquals("null", sh("settings get system fds_probe"))
        for (x in listOf("am force-stop ${ctx.packageName}", "am force-stop com.android.systemui", "settings put secure enabled_accessibility_services a", "reboot", "am kill a.b;id")) assertTrue(x, tool(true, x).isFailure)
        assertEquals(126, ShizukuShell.run("am force-stop ${ctx.packageName}").first); assertEquals(126, BuiltInShell.run("pm clear ${ctx.packageName}").first)

        // 专用设备：设上、退出，手机回到普通状态
        val stop = app.fds.OwnerDevice.blockers(); note("owner blockers: $stop")
        if (stop.isEmpty()) { note("owner: " + app.fds.OwnerDevice.enable(ctx)); assertTrue(app.fds.OwnerDevice.active(ctx)); note("owner exit: " + app.fds.OwnerDevice.exit(ctx)); assertFalse(app.fds.OwnerDevice.active(ctx)); assertFalse(ctx.packageName in sh("dpm list-owners")) }

        // 界面上每秒都会问一次，不能碰网络
        inst.runOnMainSync { repeat(3) { assertTrue(BuiltInShell.ready()); assertEquals(BuiltInShell.State.READY, BuiltInShell.state()) } }; Thread.sleep(300); assertTrue(BuiltInShell.ready())
        // FDS 那头断开（像被系统关掉）：服务还活着，自己连回来，不用重新启动
        val pid = sh("pidof fds_launcher"); val live = BuiltInShell::class.java.getDeclaredField("live").apply { isAccessible = true }.get(BuiltInShell)!!
        live.javaClass.declaredFields.first { it.type == java.net.Socket::class.java }.apply { isAccessible = true }.let { (it.get(live) as java.net.Socket).close() }
        until("it comes back by itself") { BuiltInShell.ping() }; assertEquals(pid, sh("pidof fds_launcher"))

        // 一直连不上（FDS 被系统关掉）：服务自己叫醒它。没开外部连接时不叫
        val door = BuiltInShell::class.java.getDeclaredField("door").apply { isAccessible = true }; val sp = ctx.getSharedPreferences("fds_prefs", android.content.Context.MODE_PRIVATE); val had = sp.getBoolean("relay_v3_test", false)
        fun away(on: Boolean): Int { BuiltInShell.wake(on); Thread.sleep(500); val was = app.fds.relay.WakeReceiver.count
            (door.get(BuiltInShell) as java.net.ServerSocket).close(); val l = BuiltInShell::class.java.getDeclaredField("live").apply { isAccessible = true }.get(BuiltInShell)!!
            l.javaClass.declaredFields.first { it.type == java.net.Socket::class.java }.apply { isAccessible = true }.let { (it.get(l) as java.net.Socket).close() }
            Thread.sleep(14_000); val n = app.fds.relay.WakeReceiver.count - was; BuiltInShell.init(ctx); until("back after being away", 40_000) { BuiltInShell.ping() }; return n }
        sp.edit().putBoolean("relay_v3_test", false).commit(); assertTrue(BuiltInShell.canWake); assertEquals("not asked to", 0, away(false)); assertEquals("woken once", 1, away(true)); assertEquals(pid, sh("pidof fds_launcher"))
        sp.edit().putBoolean("relay_v3_test", had).commit()

        app.fds.files.AppDataCheck.run(ctx, ::sh) { note(it) }
        ownScreen(); twoHands(); framedScreen()

        // 关掉无线调试以后还在不在：各家不一样，只记下来
        sh("settings put global adb_wifi_enabled 0"); Thread.sleep(2_500); note("still running after wireless debugging is off: ${BuiltInShell.ping()}")
        if (BuiltInShell.ready()) { BuiltInShell.stop(); until("gone") { "fds_launcher" !in sh("ps -A -o ARGS") } }
        assertEquals(BuiltInShell.State.OFF, BuiltInShell.state()); assertTrue(runCatching { BuiltInShell.run("id") }.isFailure)
    }
}
