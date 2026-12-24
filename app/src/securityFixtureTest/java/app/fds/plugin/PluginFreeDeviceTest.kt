package app.fds.plugin

import android.app.UiAutomation
import android.content.Context
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.widget.SeekBar
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.CageRuntime
import app.fds.FdsApp
import app.fds.Principals
import app.fds.core.cage.Cage
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.cage.CageRecord
import app.fds.tools.screen.FdsAccessibilityService
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** 插件自己的界面、更多工具、打开应用时自动开始。真的隔离环境、真的浮窗、真的权限核心。 */
class PluginFreeDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation(); private val ctx = inst.targetContext; private val app get() = ctx.applicationContext as FdsApp
    private val ui = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES); private val prefs = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    private var saved: Map<String, String?> = emptyMap()
    private fun sh(c: String) = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(c)).use { it.readBytes().decodeToString() }
    private fun lines() = PluginConsole.lines.toList()
    private fun until(what: String, ms: Long = 30_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!ok()) { assertTrue("$what · front=${CageRuntime.visibleApps()} out=${lines()} result=${PluginConsole.result}", System.currentTimeMillis() < end); Thread.sleep(80) } }

    @Before fun setUp() {
        check(ctx.packageName == "app.fds.android.securitytest"); saved = listOf("cage_records_v1", "principal_policies", "plugin_auto").associateWith { prefs.getString(it, null) }
        Plugins.all(ctx).forEach { Plugins.remove(ctx, it.id) }; sh("settings put global hide_error_dialogs 1"); sh("appops set " + ctx.packageName + " SYSTEM_ALERT_WINDOW allow"); sh("pm grant " + ctx.packageName + " android.permission.POST_NOTIFICATIONS")
        sh("settings put secure enabled_accessibility_services " + ctx.packageName + "/" + FdsAccessibilityService::class.java.name); sh("settings put secure accessibility_enabled 1")
        sh("wm dismiss-keyguard"); sh("cmd statusbar collapse"); sh("input keyevent 3"); until("accessibility", 40_000) { FdsAccessibilityService.instance?.rootInActiveWindow != null }
    }
    @After fun tearDown() {
        app.runner.cancel(); PluginFloatService.dismiss(); sh("input keyevent 3"); Plugins.all(ctx).forEach { Plugins.remove(ctx, it.id) }
        prefs.edit().apply { for ((k, v) in saved) if (v == null) remove(k) else putString(k, v) }.commit(); PluginAuto.reload()
        sh("settings put secure enabled_accessibility_services null"); sh("settings put secure accessibility_enabled 0"); val end = System.currentTimeMillis() + 5000; while (FdsAccessibilityService.instance != null && System.currentTimeMillis() < end) Thread.sleep(100)
    }
    private fun plugin(code: String, level: Level, vararg x: PluginPermission): Plugins.Plugin { val p = Plugins.create(ctx, "自由"); Plugins.saveCode(ctx, p.id, code); Plugins.saveAbout(ctx, p.id) { it.copy(permissions = x.toSet()) }
        assertTrue(prefs.edit().putString("cage_records_v1", JsonObject(mapOf(p.subject to Cage.encode(CageRecord(level, fallback = Level.CHAT)))).toString()).commit()); Principals.invalidate(p.subject); return Plugins.get(ctx, p.id)!! }
    private fun start(p: Plugins.Plugin) { until("free") { !app.runner.taskBusy && !PluginConsole.running }; inst.runOnMainSync { assertNull(PluginFloat.run(ctx, p, Plugins.code(ctx, p.id))) } }
    private fun views(v: View?): List<View> = if (v == null) emptyList() else listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun shown() = views(PluginFloatService.now?.root())
    private fun text(t: String) = shown().firstOrNull { it is TextView && it.text.toString() == t && it.isLaidOut }
    private fun press(v: View, along: Double = 0.5) { val p = IntArray(2); v.getLocationOnScreen(p); sh("input tap ${p[0] + (v.width * along).toInt()} ${p[1] + v.height / 2}") }

    @Test fun buttonsAndSlidersInTheFloatReachTheCode() {
        val p = plugin("""
            const ui = await panel([{type:"text",id:"t",text:"等着"},{type:"slider",id:"s",text:"速度",min:0,max:10,value:2},{type:"button",id:"go",text:"开始",main:true},{type:"button",id:"end",text:"结束"}])
            ui.on("go", async () => { ui.set("t", "速度 " + ui.value("s")); print("go " + (await fds("help")).length) })
            ui.on("s", v => print("slide " + v))
            ui.on("end", () => ui.close())
            await sleep(600)
        """.trimIndent().replace("await sleep(600)", "print('ready')"), Level.Z)
        start(p); until("panel") { text("开始") != null && shown().any { it is SeekBar && it.width > 100 } }; Thread.sleep(600)
        // 无障碍点击（智能体）到不了按钮
        val at = IntArray(2); text("开始")!!.getLocationOnScreen(at); runCatching { FdsAccessibilityService.instance!!.tapAt(at[0] + 40, at[1] + 40) }; Thread.sleep(800); assertTrue("${lines()}", lines().none { it.startsWith("go") })
        press(shown().first { it is SeekBar }, 0.8); until("slide") { lines().any { it.startsWith("slide ") } }; val v = lines().last { it.startsWith("slide ") }.removePrefix("slide "); assertTrue(v, v.toInt() in 6..10)
        press(text("开始")!!); until("set") { text("速度 $v") != null }; until("command from the button") { lines().any { it.startsWith("go ") } }
        assertTrue("界面开着就一直在", PluginConsole.running); press(text("结束")!!); until("ended") { !PluginConsole.running }; assertTrue("${PluginConsole.result}", PluginConsole.result!!.ok)
    }

    @Test fun moreToolsAreJudgedByTheCage() {
        val code = "const l = await fds.tools('计算'); print('has ' + l.some(t => t.id === 'calc.eval'))\nprint(JSON.stringify(await fds.tool('calc.eval', {expression: '6*7'})))\ntry { await fds.tool('fds.task', {task: 'x'}) } catch (e) { print('no ' + e.message) }\ntry { await fds.tool('screen.hold', {}) } catch (e) { print('use ' + e.message) }"
        start(plugin(code, Level.T, PluginPermission.TOOLS)); until("done") { !PluginConsole.running }; val out = lines()
        assertTrue("$out ${PluginConsole.result}", "has true" in out && out.any { "42" in it } && out.any { it.startsWith("no ") && "别的智能体" in it } && out.any { it.startsWith("use ") && "hold()" in it })
        // 写明了，级别不够一样不行；没写明，级别够也不行
        start(plugin("await fds.tool('calc.eval', {expression: '1+1'})", Level.CHAT, PluginPermission.TOOLS)); until("done") { !PluginConsole.running }; assertFalse(PluginConsole.result!!.ok)
        start(plugin("await fds.tool('calc.eval', {expression: '1+1'})", Level.T)); until("done") { !PluginConsole.running }; assertTrue("${PluginConsole.result}", "更多能力" in PluginConsole.result!!.message)
    }

    @Test fun openingTheChosenAppStartsItAndLeavingStopsIt() {
        val dialer = ctx.packageManager.resolveActivity(android.content.Intent(android.content.Intent.ACTION_DIAL), 0)!!.activityInfo.packageName
        val p = plugin("print('started')\nwhile (true) await sleep(0.2)", Level.Z); PluginAuto.reload(); PluginAuto.put(ctx, p.id, PluginAuto.Rule(setOf(dialer))); Thread.sleep(1500); assertFalse(PluginConsole.running)
        sh("am start -W -a android.intent.action.DIAL"); until("auto start") { PluginConsole.running && PluginConsole.of == p.id && "started" in lines() }; assertTrue("收成圆钮", PluginFloatService.now!!.folded)
        // 用户停掉后，还在这个应用里就不再开始
        app.runner.cancel(); until("stopped") { !PluginConsole.running && !app.runner.taskBusy }; Thread.sleep(2500); assertFalse(PluginConsole.running)
        sh("input keyevent 3"); Thread.sleep(2000); sh("am start -W -a android.intent.action.DIAL"); until("again") { PluginConsole.running }
        sh("input keyevent 3"); until("left") { !PluginConsole.running }; until("closed") { PluginFloatService.now == null }
        Plugins.remove(ctx, p.id); assertNull(PluginAuto.get(ctx, p.id))
    }
}
