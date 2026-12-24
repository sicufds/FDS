package app.fds.core.isolation

import android.app.ActivityManager
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.core.tool.ToolException
import app.fds.plugin.PluginSandbox
import app.fds.tools.code.JsTool
import app.fds.tools.code.LuaTool
import app.fds.tools.device.CodeExecTool
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** 智能体跑的 JavaScript 和 Lua 真的在隔离进程里：换了身份、碰不到手机、停得下来、坏了不影响别人。 */
class CodeIsolationDeviceTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    @Before fun hasTheSandbox() { check(ctx.packageName == "app.fds.android.securitytest"); assertTrue("系统没有 JavaScript 隔离环境", JsBox.supported) }

    private fun args(code: String, secs: Int = 10) = buildJsonObject { put("code", code); put("timeout_seconds", secs) }
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun js(code: String, secs: Int = 10) = JsTool(ctx).execute(args(code, secs))
    private fun lua(code: String, secs: Int = 10) = LuaTool(ctx).execute(args(code, secs))
    private fun fails(what: String, run: () -> Unit): String = try { run(); fail("$what 应该停下"); "" } catch (e: ToolException) { e.message.orEmpty() }

    @Test fun javaScriptComputesWithNothingOfThePhone() {
        js("console.log('你好', {a:1}); [1,2,3].map(x=>x*2)").let { assertEquals("你好 {\"a\":1}", it.s("output")); assertEquals("[2,4,6]", it.s("result")) }
        assertEquals("undefined undefined undefined undefined undefined",
            js("[typeof document, typeof window, typeof fetch, typeof XMLHttpRequest, typeof WebSocket].join(' ')").s("result"))
        assertEquals("5L2g 你", js("btoa(String.fromCharCode(...new TextEncoder().encode('你'))) + ' ' + new TextDecoder().decode(Uint8Array.from(atob('5L2g'), c => c.charCodeAt(0)))").s("result"))
        assertTrue(js("nope()").s("error").orEmpty().contains("nope"))
        // 上一次留下的东西带不过来
        js("globalThis.left = 1"); assertEquals("undefined", js("typeof left").s("result"))
    }

    @Test fun runawayJavaScriptStopsAndTheNextRunWorks() {
        val t = SystemClock.elapsedRealtime()
        assertTrue(fails("死循环") { js("while(true){}", 2) }.contains("超过 2 秒")); assertTrue(SystemClock.elapsedRealtime() - t < 15_000)
        assertEquals("2", js("1+1").s("result"))
        fails("占满内存") { js("const a=[];while(true)a.push(new Array(1e6).fill(Math.random()))", 30) }
        assertEquals("2", js("1+1").s("result"))
        // 用户按停止时会打断正在等的线程
        var why = ""; val job = Thread { why = fails("停止") { js("while(true){}", 30) } }.apply { start() }
        Thread.sleep(1500); val stop = SystemClock.elapsedRealtime(); job.interrupt(); job.join(5_000)
        assertFalse(job.isAlive); assertTrue(why, why.contains("已停止")); assertTrue(SystemClock.elapsedRealtime() - stop < 5_000)
        assertEquals("2", js("1+1").s("result"))
    }

    /** 系统只给一条连接：插件开着的时候，智能体的代码照样能跑，也不会把插件关掉。 */
    @Test fun aPluginAndAnAgentCanRunCodeAtTheSameTime() {
        val plugin = PluginSandbox.open(ctx)
        try {
            plugin.eval("globalThis.mine='插件的'")
            assertEquals("undefined", js("typeof mine").s("result"))
            fails("死循环") { js("while(true){}", 1) }
            assertEquals("插件的", plugin.eval("mine"))
        } finally { plugin.close() }
        assertEquals("2", js("1+1").s("result"))
    }

    @Test fun workspaceScriptsKeepTestsAndLineNumbers() {
        val tool = CodeExecTool(ctx)
        fun run(code: String) = tool.execute(buildJsonObject { put("main", "_iso.js"); put("code", code) })
        run("function add(a,b){return a+b}\ntest('加法', function(){ assertEq(add(1,2), 3) })\nconsole.log(add(2,3))").s("output").orEmpty().let { assertTrue(it, it.contains("5") && it.contains("通过 1/1")) }
        fails("第三行出错") { run("var a = 1\nvar b = 2\nmissing(a, b)\n") }.let { assertTrue(it, it.contains("第 3 行") && it.contains("missing")) }
    }

    @Test fun luaRunsAsSomeoneElseAndLeavesNothingBehind() {
        lua("print('你好') return 6*7").let { assertEquals("你好\n", it.s("output")); assertEquals("42", it.s("result")) }
        assertTrue("uid ${LuaBox.lastUid}", LuaBox.lastUid % 100_000 in 90_000..99_999)
        assertTrue(lua("error('坏了')").s("error").orEmpty().contains("坏了"))
        lua("left = 1"); assertEquals("nil", lua("return type(left)").s("result"))
        assertTrue(fails("死循环") { lua("while true do end", 1) }.contains("超过 1 秒"))
        // 占满内存只结束它自己的进程
        fails("占满内存") { val r = lua("local t={} while true do t[#t+1]=('x'):rep(900000)..#t end", 20); if (r.s("error") != null) throw ToolException("X", r.s("error")!!) }
        assertEquals("2", lua("return 1+1").s("result"))
        val am = ctx.getSystemService(ActivityManager::class.java); val end = SystemClock.elapsedRealtime() + 10_000
        fun left() = am.runningAppProcesses.orEmpty().filter { ":lua" in it.processName }
        while (left().isNotEmpty() && SystemClock.elapsedRealtime() < end) Thread.sleep(200)
        assertTrue(left().joinToString { it.processName }, left().isEmpty())
    }
}
