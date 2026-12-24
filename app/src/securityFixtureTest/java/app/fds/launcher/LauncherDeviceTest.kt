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

    /** 让系统打开配对，拿到它显示的六位码和端口。 */
    private fun window(): Pair<String, Int> {
        var code = ""; var port = 0; val both = CountDownLatch(2)
        val r = object : BroadcastReceiver() { override fun onReceive(c: Context?, i: Intent) {
            i.getStringExtra("pairing_code")?.takeIf { code.isEmpty() }?.let { code = it; both.countDown() }
            i.getIntExtra("adb_port", 0).takeIf { it > 0 && port == 0 }?.let { port = it; both.countDown() } } }
        ui.adoptShellPermissionIdentity()
        ctx.registerReceiver(r, IntentFilter("com.android.server.adb.WIRELESS_DEBUG_PAIRING_RESULT"), null, null, Context.RECEIVER_EXPORTED)
        try { note("pairing window: " + sh("service call adb 8").take(60)); assertTrue("code=${code.length} port=$port", both.await(20, TimeUnit.SECONDS)) } finally { ctx.unregisterReceiver(r); ui.dropShellPermissionIdentity() }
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

            val taken = runCatching { own { app.fds.tools.device.OpenAppTool(ctx).execute(args("package" to dialer)) } }.exceptionOrNull(); assertTrue("$taken", "用户正开着" in taken?.message.orEmpty())
            assertTrue("$taken", runCatching { own { app.fds.tools.device.OpenAppTool(ctx).execute(args("package" to "com.android.settings")) } }.isFailure || dialer == front())
            assertTrue(runCatching { own { app.fds.tools.device.NavTool().execute(args("action" to "home")) } }.isFailure); assertEquals(dialer, front())
            note("back: " + own { app.fds.tools.screen.BackTool().execute(args()) }.toString().take(200)); assertEquals(dialer, front())

            // 用户自己伸手
            SideScreen.byUser(side, 300, 900, 300, 900, 50); assertEquals(dialer, front())

            SideScreen.close(me); assertEquals(null, SideScreen.lost(ctx, me, "screen.read")); until("the screen is gone") { ctx.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(side.id) == null }
            dump("after close"); assertEquals(dialer, front())

            // 用户关掉、服务停掉：先说清楚一次；中途没了的那一步什么也点不到
            val again = SideScreen.open(ctx, me, "测试"); SideScreen.within(me) { SideScreen.close(me, "用户关掉了你自己的屏幕"); Thread.sleep(500)
                assertEquals(again, SideScreen.current()); assertEquals(null, s().rootInActiveWindow); assertFalse(runCatching { s().tapAt(300, 300, 60, true) }.getOrDefault(false)); assertTrue("用户关掉了" in SideScreen.lost(ctx, me, "screen.tap").orEmpty()) }
            assertTrue("用户关掉了" in SideScreen.lost(ctx, me, "screen.tap").orEmpty()); assertEquals(null, SideScreen.lost(ctx, me, "screen.tap")); assertEquals(dialer, front())
        } finally { SideScreen.close(me); sh("settings put secure enabled_accessibility_services null"); sh("settings put secure accessibility_enabled 0") }
    }

    @Test fun pairsStartsRunsAndStopsWithTheSystemsOwnWirelessDebugging() {
        assumeTrue(BuiltInShell.supported); BuiltInShell.init(ctx); BuiltInShell.forget(); assertEquals(BuiltInShell.State.UNPAIRED, BuiltInShell.state())
        sh("svc wifi enable"); until("wifi", 40_000) { "is connected to" in sh("cmd wifi status") }
        val bssid = Regex("BSSID: ([0-9a-f:]{17})").find(sh("cmd wifi status"))?.groupValues?.get(1); note("wifi $bssid")
        sh("settings put global adb_wifi_enabled 1"); Thread.sleep(1_500); sh("service call adb 4 i32 1 s16 $bssid"); Thread.sleep(500); sh("settings put global adb_wifi_enabled 1")
        var wifi = 0; note("supported ${sh("service call adb 12")} enabled ${sh("settings get global adb_wifi_enabled")} server '${sh("getprop persist.adb.tls_server.enable")}' port '${sh("getprop service.adb.tls.port")}' asked ${sh("service call adb 10")}")
        // 端口属性不一定让 shell 读，问系统服务
        until("wireless debugging is on", 60_000) { wifi = Regex("Parcel\\(00000000 ([0-9a-f]{8})").find(sh("service call adb 10"))?.groupValues?.get(1)?.toLong(16)?.toInt() ?: 0; if (wifi !in 1024..65535) wifi = find(false) ?: 0; wifi in 1024..65535 }
        note("connect port ok, found by broadcast: ${find(false) == wifi}")

        // 没配对过：系统不认；码不对：配不上
        // 模拟器的系统可能不核对钥匙（ro.adb.secure=0），那时陌生的钥匙也能连
        val strict = sh("getprop ro.adb.secure") == "1"; note("system checks keys: $strict")
        val stranger = runCatching { AdbLink.run(AdbIdentity.create(), wifi, "id", ByteArray(0)) }.exceptionOrNull(); if (strict) assertTrue("$stranger", stranger is AdbLink.NotPaired) else assertEquals(null, stranger)
        val (one, p1) = window(); val wrong = (if (one[0] == '9') "1" else "9") + one.drop(1)
        val bad = runCatching { BuiltInShell.pair(p1, wrong.toCharArray()) }.exceptionOrNull(); assertTrue("$bad", bad is AdbLink.WrongCode); assertEquals(BuiltInShell.State.UNPAIRED, BuiltInShell.state())
        sh("service call adb 11"); Thread.sleep(1_000)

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

        ownScreen()

        // 关掉无线调试以后还在不在：各家不一样，只记下来
        sh("settings put global adb_wifi_enabled 0"); Thread.sleep(2_500); note("still running after wireless debugging is off: ${BuiltInShell.ping()}")
        if (BuiltInShell.ready()) { BuiltInShell.stop(); until("gone") { "fds_launcher" !in sh("ps -A -o ARGS") } }
        assertEquals(BuiltInShell.State.OFF, BuiltInShell.state()); assertTrue(runCatching { BuiltInShell.run("id") }.isFailure)
    }
}
