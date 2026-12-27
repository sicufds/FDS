package app.fds.plugin

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.CageRuntime
import app.fds.Characters
import app.fds.FdsApp
import app.fds.LogTasks
import app.fds.Principals
import app.fds.core.cage.Ban
import app.fds.core.cage.Cage
import app.fds.core.cage.CageGate
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.cage.CageRecord
import app.fds.core.cage.Kind
import app.fds.core.tool.ToolCall
import app.fds.core.tool.ToolResult
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** 手机里的智能体运行插件：真的权限核心、真的隔离环境、真的对话记录。 */
class PluginAiDeviceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext; private val app get() = ctx.applicationContext as FdsApp
    private val prefs = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE); private var saved: Map<String, String?> = emptyMap(); private var n = 0
    private val me get() = "local:" + Principals.pinLocal(ctx).roleId

    @Before fun setUp() {
        check(ctx.packageName == "app.fds.android.securitytest"); saved = listOf("cage_records_v1", "principal_policies", "plugin_recent").associateWith { prefs.getString(it, null) }
        Plugins.all(ctx).forEach { Plugins.remove(ctx, it.id) }; levels()
    }
    @After fun tearDown() {
        app.runner.stopAll(); PluginFloatService.dismiss(); until("idle") { !app.runner.plugins.busy }; Plugins.all(ctx).forEach { Plugins.remove(ctx, it.id) }
        prefs.edit().apply { for ((k, v) in saved) if (v == null) remove(k) else putString(k, v) }.commit()
    }
    private fun until(what: String, ms: Long = 30_000, ok: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!ok()) { assertTrue(what, System.currentTimeMillis() < end); Thread.sleep(80) } }
    private fun levels(vararg more: Pair<String, CageRecord>, bans: Set<Ban> = emptySet()) { val m = mapOf(me to CageRecord(Level.Z, fallback = Level.CHAT, bans = bans)) + more
        assertTrue(prefs.edit().putString("cage_records_v1", JsonObject(m.mapValues { Cage.encode(it.value) }).toString()).commit()); m.keys.forEach { if (it == me) Principals.put(ctx, it, Principals.Policy()) else Principals.invalidate(it) } }
    private fun plugin(title: String, code: String, vararg x: PluginPermission): Plugins.Plugin { val p = Plugins.create(ctx, title); Plugins.saveCode(ctx, p.id, code); Plugins.saveAbout(ctx, p.id) { it.copy(permissions = x.toSet()) }; return Plugins.get(ctx, p.id)!! }
    private fun call(op: String, name: String? = null, wait: Int? = null): ToolResult = app.core.coordinator.submit(ToolCall("plugin-ai-" + System.nanoTime() + n++, "plugin.$op", buildJsonObject { name?.let { put("plugin", it) }; wait?.let { put("wait", it) } }), Principals.pinLocal(ctx))
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun ok(r: ToolResult): JsonObject { assertTrue("$r", r is ToolResult.Success); return (r as ToolResult.Success).data }
    private fun lines(o: JsonObject) = (o["output"] as JsonArray).map { (it as JsonPrimitive).content }

    @Test fun itRunsOnlyWithTheUsersSwitchAndBringsTheResultBack() {
        val p = plugin("数一数", "print('一')\nawait sleep(0.3)\nprint('二')")
        assertFalse("默认不允许", PluginAllow.on(ctx, p.id)); (call("run", "数一数") as ToolResult.Failure).let { assertTrue(it.message, "允许 AI 运行" in it.message) }; assertFalse(app.runner.plugins.has(p.id))
        PluginAllow.put(ctx, p.id, true); val o = ok(call("run", "数一数插件", 30)); assertEquals("$o", "运行完成", o.s("state")); assertEquals(listOf("一", "二"), lines(o))
        // 记进任务记录，写明是谁启动的；也算进常用
        val t = LogTasks.split(app.log.readAll()).last { it.plugin == "数一数" }; assertEquals(LogTasks.Outcome.DONE, LogTasks.outcome(t)); assertTrue(t.by, t.by.endsWith("启动")); assertEquals(listOf(p.id), PluginUse.top(ctx, 3, setOf(p.id)))
        // 已经把结果交给它了，不再往对话里写一遍
        Thread.sleep(1_500); assertNotEquals(PluginAi.note("数一数"), app.conversation.view().lastOrNull()?.task)
        assertTrue(call("run", "没有这个") is ToolResult.Failure)
    }

    @Test fun aLateResultIsWrittenIntoItsChat() {
        val p = plugin("慢慢来", "await sleep(3)\nprint('到了')"); PluginAllow.put(ctx, p.id, true); assertEquals("正在运行", ok(call("run", "慢慢来", 0)).s("state"))
        until("written") { app.conversation.view().lastOrNull()?.task == PluginAi.note("慢慢来") }; val a = app.conversation.view().last().answer; assertTrue(a, "运行完成" in a && "到了" in a)
        // 出错也要说清楚；停下来的不用再报
        Plugins.saveCode(ctx, p.id, "while (true) await sleep(0.1)"); assertEquals("正在运行", ok(call("run", "慢慢来", 0)).s("state")); assertEquals("已停止", ok(call("stop", "慢慢来")).s("state")); until("stopped") { !app.runner.plugins.has(p.id) }
        assertEquals("已停止", ok(call("result", "慢慢来", 5)).s("state"))
    }

    @Test fun theUsersOwnRunIsNotHandedOver() {
        val p = plugin("私事", "print('只给我看')\nawait sleep(2)"); PluginAllow.put(ctx, p.id, true); InstrumentationRegistry.getInstrumentation().runOnMainSync { assertNull(PluginFloat.run(ctx, p, Plugins.code(ctx, p.id))) }
        until("printed") { PluginConsole.of(p.id).lines.isNotEmpty() }; val o = ok(call("result", "私事", 0)); assertEquals("正在运行", o.s("state")); assertFalse("$o", "只给我看" in o.toString())
    }

    /** 插件级别再高，启动它的智能体被禁止的事也做不成；用户自己运行时不受影响。 */
    @Test fun whatTheAgentMayNotDoItCannotDoThroughAPlugin() {
        val p = plugin("代劳", "try { await fds('file ls /sdcard/Secret'); print('看到了') } catch (e) { print('不行 ' + e.message) }", PluginPermission.FILES); PluginAllow.put(ctx, p.id, true)
        levels(p.subject to CageRecord(Level.T), bans = setOf(Ban(Ban.ALL, Kind.FOLDER, "Secret")))
        val o = ok(call("run", "代劳", 30)); assertEquals("$o", "运行完成", o.s("state")); lines(o).single().let { assertTrue(it, it.startsWith("不行") && "启动这个插件的" in it) }
        until("free") { !app.runner.plugins.busy }; assertNull(PluginLanes.starter(p.subject))
        val d = app.core.registry.get("fs.list")!!.descriptor; assertEquals(CageGate.Verdict.DIRECT, CageRuntime.decide(ctx, p.subject, null, d, buildJsonObject { put("path", "Secret") }).verdict)
    }

    @Test fun removingOrReplacingAPluginClosesTheSwitch() {
        val p = plugin("换掉", "print(1)"); PluginAllow.put(ctx, p.id, true); Plugins.remove(ctx, p.id); assertFalse(PluginAllow.on(ctx, p.id))
        assertTrue(Characters.activeId(prefs) in Characters.ids(prefs))
    }
}
