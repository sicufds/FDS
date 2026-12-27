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
    /** 正在看的那个插件的输出。 */
    @Volatile private var cur = "none"
    private fun con() = PluginConsole.of(cur)
    private fun sh(c: String) = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(c)).use { it.readBytes().decodeToString() }
    private fun lines() = con().lines.toList()
    private fun until(what: String, ms: Long = 30_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!ok()) { assertTrue("$what · front=${CageRuntime.visibleApps()} out=${lines()} result=${con().result}", System.currentTimeMillis() < end); Thread.sleep(80) } }

    @Before fun setUp() {
        check(ctx.packageName == "app.fds.android.securitytest"); saved = listOf("cage_records_v1", "principal_policies", "plugin_auto").associateWith { prefs.getString(it, null) }
        Plugins.all(ctx).forEach { Plugins.remove(ctx, it.id) }; sh("settings put global hide_error_dialogs 1"); sh("appops set " + ctx.packageName + " SYSTEM_ALERT_WINDOW allow"); sh("pm grant " + ctx.packageName + " android.permission.POST_NOTIFICATIONS")
        sh("settings put secure enabled_accessibility_services " + ctx.packageName + "/" + FdsAccessibilityService::class.java.name); sh("settings put secure accessibility_enabled 1")
        sh("wm dismiss-keyguard"); sh("cmd statusbar collapse"); sh("input keyevent 3"); until("accessibility", 40_000) { FdsAccessibilityService.instance?.rootInActiveWindow != null }
    }
    @After fun tearDown() {
        app.runner.stopAll(); PluginFloatService.dismiss(); sh("input keyevent 3"); Plugins.all(ctx).forEach { Plugins.remove(ctx, it.id) }
        prefs.edit().apply { for ((k, v) in saved) if (v == null) remove(k) else putString(k, v) }.commit(); PluginAuto.reload()
        sh("settings put secure enabled_accessibility_services null"); sh("settings put secure accessibility_enabled 0"); val end = System.currentTimeMillis() + 5000; while (FdsAccessibilityService.instance != null && System.currentTimeMillis() < end) Thread.sleep(100)
    }
    private fun plugin(code: String, level: Level, vararg x: PluginPermission): Plugins.Plugin { val p = Plugins.create(ctx, "自由"); Plugins.saveCode(ctx, p.id, code); Plugins.saveAbout(ctx, p.id) { it.copy(permissions = x.toSet()) }
        assertTrue(prefs.edit().putString("cage_records_v1", JsonObject(mapOf(p.subject to Cage.encode(CageRecord(level, fallback = Level.CHAT)))).toString()).commit()); Principals.invalidate(p.subject); return Plugins.get(ctx, p.id)!! }
    private fun start(p: Plugins.Plugin) { until("free") { !app.runner.plugins.busy }; cur = p.id; inst.runOnMainSync { assertNull(PluginFloat.run(ctx, p, Plugins.code(ctx, p.id))) } }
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
        assertTrue("界面开着就一直在", con().running); press(text("结束")!!); until("ended") { !con().running }; assertTrue("${con().result}", con().result!!.ok)
    }

    private fun titled(t: String, code: String, level: Level, vararg x: PluginPermission): Plugins.Plugin { val p = Plugins.create(ctx, t); Plugins.saveCode(ctx, p.id, code); Plugins.saveAbout(ctx, p.id) { it.copy(permissions = x.toSet()) }
        val old = kotlinx.serialization.json.Json.parseToJsonElement(prefs.getString("cage_records_v1", null) ?: "{}") as JsonObject
        assertTrue(prefs.edit().putString("cage_records_v1", JsonObject(old + (p.subject to Cage.encode(CageRecord(level, fallback = Level.CHAT)))).toString()).commit()); Principals.invalidate(p.subject); return Plugins.get(ctx, p.id)!! }
    private fun begin(p: Plugins.Plugin) = inst.runOnMainSync { assertNull(PluginFloat.run(ctx, p, Plugins.code(ctx, p.id))) }
    private fun out(p: Plugins.Plugin) = PluginConsole.of(p.id)
    private fun size(p: Plugins.Plugin) = out(p).lines.size + out(p).dropped

    /** 几个插件同时跑：输出各是各的，停一个不影响别的，智能体的停止也不影响它们；最多四个。 */
    @Test fun severalRunSideBySideAndEachStopsAlone() {
        val l = (1..5).map { titled("同时 $it", "await store.set('me', $it)\nlet n = 0\nwhile (true) { print('$it-' + await store.get('me') + '-' + n++); await fds('help'); await sleep(0.1) }", Level.Z) }
        l.take(4).forEach(::begin); l.take(4).forEach { p -> until("${p.manifest.title} runs") { size(p) > 5 } }
        assertFalse("不占智能体的位置", app.runner.taskBusy); inst.runOnMainSync { assertEquals(PluginLanes.FULL, PluginFloat.run(ctx, l[4], "print(1)")); assertTrue("同一个不能开两次", PluginFloat.run(ctx, l[0], "print(1)") != null) }
        l.take(4).forEachIndexed { n, p -> assertTrue("${out(p).lines.toList()}", out(p).lines.toList().all { it.startsWith("${n + 1}-${n + 1}-") }) }
        app.runner.plugins.stop(l[1].id); until("second stopped") { !out(l[1]).running && !app.runner.plugins.has(l[1].id) }; assertEquals(PluginSession.STOPPED, out(l[1]).result)
        app.runner.cancel(); val was = listOf(0, 2, 3).associateWith { size(l[it]) }; Thread.sleep(2_000)
        for ((n, k) in was) assertTrue("$n: $k -> ${size(l[n])} ${out(l[n]).result}", out(l[n]).running && size(l[n]) > k + 3)
        begin(l[4]); until("room for the fifth") { size(l[4]) > 2 }; inst.runOnMainSync { assertEquals(listOf(0, 2, 3, 4).map { l[it].id }, PluginConsole.live.toList()) }
        app.runner.stopAll(); until("all stopped") { !app.runner.plugins.busy && PluginConsole.live.isEmpty() }
    }

    /** 浮窗里列出正在跑的每一个，单独停；点名字换过去。 */
    @Test fun theFloatListsEveryRunningPlugin() {
        val a = titled("甲插件", "while (true) { print('甲'); await sleep(0.2) }", Level.Z); val b = titled("乙插件", "while (true) { print('乙'); await sleep(0.2) }", Level.Z)
        begin(a); begin(b); until("both") { size(a) > 1 && size(b) > 1 }; inst.runOnMainSync { assertNull(PluginFloatService.open(ctx, a.id)) }
        until("the other is listed") { text("乙插件") != null && text("甲插件") != null }; Thread.sleep(600)
        press(text("乙插件")!!); until("switched") { text("其他正在运行的") != null && shown().filterIsInstance<TextView>().any { it.text.toString() == "乙" } }
        // 名单里那一个「停止」在下面大按钮之外：停的是甲。输出还在变多时卡片会长高，等按钮停在一个地方再点
        fun stop() = shown().filterIsInstance<TextView>().last { it.text.toString() == "停止" }
        fun at() = IntArray(2).also { stop().getLocationOnScreen(it) }.toList()
        until("the output fills the card") { size(b) > 12 }; var spot = at(); until("the button stays put") { Thread.sleep(700); val now = at(); (now == spot).also { spot = now } }
        press(stop()); until("first stopped · button $spot now ${at()} size ${ctx.resources.displayMetrics.heightPixels}") { !out(a).running }; assertTrue(out(b).running)
    }

    /** 两个插件都要点屏幕：排队轮流，谁也不会插进另一个的动作里。 */
    @Test fun fingersAreTakenInTurns() {
        val m = ctx.resources.displayMetrics; val had = prefs.getBoolean("allow_touch", false); prefs.edit().putBoolean("allow_touch", true).commit(); sh("am start -W -a android.intent.action.DIAL"); Thread.sleep(1_500)
        fun code(k: Int) = "for (let i = 0; i < 3; i++) { const a = Date.now(); await swipe(${m.widthPixels / 2 - 60}, ${m.heightPixels / 2 + k}, ${m.widthPixels / 2 + 60}, ${m.heightPixels / 2 + k}, 400); print('s ' + a + ' ' + Date.now()); await sleep(0.3) }"
        try { val a = titled("手一", code(0), Level.T, PluginPermission.SCREEN); val b = titled("手二", code(40), Level.T, PluginPermission.SCREEN); begin(a); begin(b); until("both done", 60_000) { !out(a).running && !out(b).running }
            assertTrue("${out(a).result} ${out(b).result}", out(a).result!!.ok && out(b).result!!.ok); assertEquals(3, out(a).lines.size); assertEquals(3, out(b).lines.size)
        } finally { prefs.edit().putBoolean("allow_touch", had).commit() }
    }

    @Test fun moreToolsAreJudgedByTheCage() {
        val code = "const l = await fds.tools('计算'); print('has ' + l.some(t => t.id === 'calc.eval'))\nprint(JSON.stringify(await fds.tool('calc.eval', {expr: '6*7'})))\ntry { await fds.tool('fds.task', {task: 'x'}) } catch (e) { print('no ' + e.message) }\ntry { await fds.tool('screen.hold', {}) } catch (e) { print('use ' + e.message) }"
        start(plugin(code, Level.T, PluginPermission.TOOLS)); until("done") { !con().running }; val out = lines()
        assertTrue("$out ${con().result}", "has true" in out && out.any { "42" in it } && out.any { it.startsWith("no ") && "别的智能体" in it } && out.any { it.startsWith("use ") && "hold()" in it })
        // 写明了，级别不够一样不行；没写明，级别够也不行
        start(plugin("await fds.tool('calc.eval', {expr: '1+1'})", Level.CHAT, PluginPermission.TOOLS)); until("done") { !con().running }; assertFalse(con().result!!.ok)
        start(plugin("await fds.tool('calc.eval', {expr: '1+1'})", Level.T)); until("done") { !con().running }; assertTrue("${con().result}", "更多能力" in con().result!!.message)
    }

    @Test fun openingTheChosenAppStartsItAndLeavingStopsIt() {
        val dialer = ctx.packageManager.resolveActivity(android.content.Intent(android.content.Intent.ACTION_DIAL), 0)!!.activityInfo.packageName
        val p = plugin("print('started')\nwhile (true) await sleep(0.2)", Level.Z); cur = p.id; PluginAuto.reload(); PluginAuto.put(ctx, p.id, PluginAuto.Rule(setOf(dialer))); Thread.sleep(1500); assertFalse(con().running)
        sh("am start -W -a android.intent.action.DIAL"); until("auto start") { con().running && "started" in lines() }; assertTrue("收成圆钮", PluginFloatService.now!!.folded)
        // 用户停掉后，还在这个应用里就不再开始
        app.runner.stopAll(); until("stopped") { !con().running && !app.runner.plugins.busy }; Thread.sleep(2500); assertFalse(con().running)
        sh("input keyevent 3"); Thread.sleep(2000); sh("am start -W -a android.intent.action.DIAL"); until("again") { con().running }
        sh("input keyevent 3"); until("left") { !con().running }; until("closed") { PluginFloatService.now == null }
        Plugins.remove(ctx, p.id); assertNull(PluginAuto.get(ctx, p.id))
    }
}
