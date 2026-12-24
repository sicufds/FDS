package app.fds.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.nsd.NsdManager
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.tools.shizuku.ShizukuShell
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** 内置高级权限：和系统真正的无线调试配对、连接、启动，再执行命令、停止、拒绝冒充。 */
class LauncherDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation(); private val ctx = inst.targetContext; private val ui = inst.uiAutomation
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

        // 关掉无线调试以后还在不在：各家不一样，只记下来
        sh("settings put global adb_wifi_enabled 0"); Thread.sleep(2_500); note("still running after wireless debugging is off: ${BuiltInShell.ping()}")
        if (BuiltInShell.ready()) { BuiltInShell.stop(); until("gone") { "fds_launcher" !in sh("ps -A -o ARGS") } }
        assertEquals(BuiltInShell.State.OFF, BuiltInShell.state()); assertTrue(runCatching { BuiltInShell.run("id") }.isFailure)
    }
}
