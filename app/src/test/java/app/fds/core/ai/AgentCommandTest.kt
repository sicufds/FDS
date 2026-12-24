package app.fds.core.ai

import app.fds.core.execution.InMemoryAuditSink
import app.fds.core.execution.RequestCoordinator
import app.fds.core.policy.PolicyEngine
import app.fds.core.policy.StaticCapabilityChecker
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 手机里的智能体用 fds 命令：每一步都和直接调用那个工具走同一个入口。 */
class AgentCommandTest {
    private class Fake(id: String, ask: Boolean, val ran: MutableList<String>, val reply: (JsonObject) -> String) : Tool {
        override val descriptor = ToolDescriptor(id, 1, id, "测试用", buildJsonObject { put("type", "object"); put("additionalProperties", true) }, if (ask) RiskLevel.MEDIUM else RiskLevel.LOW,
            emptySet(), if (ask) ApprovalMode.ALWAYS else ApprovalMode.NEVER, 2_000, !ask)
        override fun describeAction(arguments: JsonObject) = descriptor.id
        override fun execute(arguments: JsonObject): JsonObject { ran.add(descriptor.id); return Json.parseToJsonElement(reply(arguments)).jsonObject }
    }

    private class Phone(val approve: Boolean = true, val hidden: Set<String> = emptySet(), val stopAfter: String? = null) {
        val ran = ArrayList<String>(); val asked = ArrayList<String>(); val events = ArrayList<String>(); val steps = ArrayList<String>()
        var tools: JsonArray = JsonArray(emptyList())
        private val registry = ToolRegistry().apply {
            fun tool(id: String, ask: Boolean = false, reply: (JsonObject) -> String) = register(Fake(id, ask, ran, reply))
            tool("fs.list") { """{"total":2,"items":[{"name":"a.apk","dir":false,"bytes":5},{"name":"b.txt","dir":false,"bytes":7}]}""" }
            tool("fs.delete", ask = true) { """{"deleted":true}""" }
            tool("fs.edit") { """{"edited":"x","count":1}""" }
            tool("doc.read") { """{"kind":"text","total_chars":2,"offset":0,"text":"你好"}""" }
            tool("device.list_apps") { """{"total":1,"shown":1,"apps":[{"label":"计算器","package":"com.calc"}]}""" }
            tool("device.open_app") { a -> """{"launch_requested":true,"package":"${(a["package"] as JsonPrimitive).content}"}""" }
            tool("screen.read") { """{"package":"com.calc","truncated":false,"texts":["5888"],"elements":[]}""" }
        }

        /** 带 import fds 的代码：工具只登记，运行由任务循环发起，里面每一步都回到任务循环。 */
        fun code(vararg lines: Pair<String, JsonObject>): Pair<String, List<String>> {
            val got = ArrayList<String>(); val fake = Fake("code.exec", false, ran) { app.fds.tools.device.FdsScript.offer("/ws", "_run.py", "import fds").toString() }
            registry.register(object : Tool by fake, app.fds.tools.device.FdsScript.Runner {
                override fun runFds(job: app.fds.tools.device.FdsScript.Job, totalMs: Long, host: app.fds.tools.device.FdsScript.Host): JsonObject {
                    val n = java.util.concurrent.atomic.AtomicInteger(); for ((t, a) in lines) got.add(app.fds.tools.device.FdsScript.step(host, t, a.toString(), n)); return buildJsonObject { put("ok", true); put("output", "end") }
                }
            })
            return run("x", "code_exec") to got
        }

        /** 让智能体只说一句命令，返回它收到的结果。 */
        fun run(command: String, tool: String = "fds"): String {
            var got = ""; var calls = 0
            val backend = object : ChatBackend {
                override fun complete(messages: JsonArray, tools: JsonArray): JsonObject {
                    this@Phone.tools = tools
                    if (calls++ > 0) { got = ((messages.last { ((it as JsonObject)["role"] as JsonPrimitive).content == "tool" } as JsonObject)["content"] as JsonPrimitive).content
                        return buildJsonObject { put("role", "assistant"); put("content", "好了") } }
                    return buildJsonObject { put("role", "assistant"); put("content", ""); put("tool_calls", buildJsonArray { add(buildJsonObject {
                        put("id", "1"); put("type", "function"); put("function", buildJsonObject { put("name", tool); put("arguments", buildJsonObject { put("command", command) }.toString()) }) }) }) }
                }
            }
            AgentLoop(registry, RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), InMemoryAuditSink()), backend,
                askApproval = { id, _ -> asked.add(id); approve }, onEvent = { events.add(it) }, onStep = { steps.add(it) }, hiddenTools = hidden,
                isCancelled = { stopAfter != null && stopAfter in ran }).run("测试")
            return got
        }
        fun offered() = tools.map { (((it as JsonObject)["function"] as JsonObject)["name"] as JsonPrimitive).contentOrNull }
    }

    @Test fun severalStepsRunFromOneMessage() {
        val p = Phone(); val out = p.run("fds app open 计算器 && fds file ls /sdcard/Download")
        assertEquals(listOf("device.list_apps", "device.open_app", "fs.list"), p.ran)
        assertTrue(out, "a.apk" in out); assertTrue(out, "\"ok\"" !in out)
        // 每一步都照常记下来
        assertTrue(p.events.toString(), p.events.any { "AI 请求：device.open_app" in it } && p.events.any { "AI 请求：fs.list" in it }); assertEquals(3, p.steps.size)
    }

    /** 屏幕上有没有通知确认不了时，命令也看不到内容，提示里写的是命令。 */
    @Test fun theNotificationGuardAppliesToCommands() {
        val out = Phone().run("fds screen read"); assertTrue(out, "5888" !in out && "fds screen back" in out && "screen.back" !in out)
    }

    @Test fun aStepThatNeedsAPopupStillAsks() {
        val yes = Phone(); yes.run("fds file rm /sdcard/Download/a.apk"); assertEquals(listOf("fs.delete"), yes.asked); assertTrue("fs.delete" in yes.ran)
        val no = Phone(approve = false); val out = no.run("fds file rm /sdcard/Download/a.apk && fds screen read")
        assertEquals(listOf("fs.delete"), no.asked); assertFalse("fs.delete" in no.ran); assertFalse("screen.read" in no.ran)
        assertTrue(out, "用户没有同意" in out && "command_failed" in out && "后面 1 条没有执行" in out)
    }

    @Test fun whatIsClosedToTheAgentStaysClosed() {
        val p = Phone(hidden = setOf("fs.delete")); val out = p.run("fds file rm /sdcard/Download/a.apk")
        assertTrue(out, "没有对你开放" in out); assertEquals(emptyList<String>(), p.asked); assertFalse("fs.delete" in p.ran)
        // 一样都没开放时，连这个工具也不给，写了也不执行
        val none = Phone(hidden = setOf("fs.list", "screen.read", "device.open_app", "fs.delete")); val r = none.run("fds file rm /sdcard/Download/a.apk")
        assertFalse("fds" in none.offered()); assertTrue(none.ran.isEmpty()); assertTrue(r, "\"ok\":false" in r)
        assertTrue("fds" in p.offered())
    }

    @Test fun lookingUpAnAppIsAStepLikeAnyOther() {
        val p = Phone(hidden = setOf("device.list_apps")); val out = p.run("fds app open 计算器")
        assertTrue(out, "没有对你开放" in out); assertFalse("device.open_app" in p.ran)
    }

    @Test fun theReadBeforeEditRuleHoldsAndIsToldInCommands() {
        val p = Phone(); val f = "/sdcard/Download/b.txt"; val out = p.run("fds file replace $f 你 我")
        assertTrue(out, "fds file cat" in out && "file.read" !in out); assertFalse("fs.edit" in p.ran)
        val q = Phone(); q.run("fds file cat $f && fds file replace $f 你 我"); assertTrue(q.ran.toString(), "fs.edit" in q.ran)
    }

    @Test fun theDetailedRulesStillComeWithTheFirstFileStep() {
        app.fds.Manuals.put("测试细则C", "\n【测试细则C】先列给用户看", listOf("fs."))
        val out = Phone().run("fds file ls /sdcard/Download && fds file ls /sdcard/Download")
        assertEquals(out, 2, out.split("【细则·测试细则C】").size); assertTrue(out, out.indexOf("a.apk") < out.indexOf("【细则·"))
    }

    @Test fun stoppingEndsTheRestOfTheCommand() {
        val p = Phone(stopAfter = "screen.read"); p.run("fds screen read\nfds file ls /sdcard/Download\nfds file rm /sdcard/Download/a.apk")
        assertEquals(listOf("screen.read"), p.ran); assertTrue(p.asked.isEmpty())
    }

    @Test fun mistakesTeachAndNothingRuns() {
        val p = Phone(); val out = p.run("fds screen read && fds file lss /sdcard/Download")
        assertTrue(out, "没有执行" in out && "ls" in out); assertTrue(p.ran.isEmpty())
        assertTrue(Phone().run("fds help").let { "fds file ls" in it && "fds wait" !in it })
        assertTrue(Phone().run("fds file ls files/a.txt").contains("工作区"))
    }

    private fun cmd(s: String) = "__fds" to buildJsonObject { put("command", s) }

    @Test fun codeWithFdsAsksForEachStepAndStopsWhereTheUserSaysNo() {
        val p = Phone(); val (out, got) = p.code(cmd("fds file ls '/sdcard/Download' --json"), cmd("fds file rm '/sdcard/Download/a.apk'"), cmd("fds file write '/sdcard/a' 'x\\ny'"), "gh.push" to buildJsonObject { })
        assertTrue(out, "end" in out); assertEquals(listOf("code.exec", "fs.list", "fs.delete"), p.ran); assertEquals(listOf("fs.delete"), p.asked)
        assertTrue(got[0], "a.apk" in got[0] && "\"ok\":true" in got[0]); assertTrue(got[2], "没有对你开放" in got[2]); assertTrue(got[3], "不能用这个工具" in got[3])
        val no = Phone(approve = false); assertTrue("用户没有同意" in no.code(cmd("fds file rm '/sdcard/Download/a.apk'")).second.single()); assertEquals(listOf("code.exec"), no.ran)
        val shut = Phone(hidden = setOf("screen.elements")); assertTrue("没有对你开放" in shut.code("screen.elements" to buildJsonObject { }).second.single())
    }

    @Test fun onlyRealImportsCountAndEachPermitWorksOnce() {
        val s = app.fds.tools.device.FdsScript
        for (y in listOf("import fds", "x=1\n  import os, fds", "from fds import file", "import json as j, fds")) assertTrue(y, s.uses(y))
        for (n in listOf("import fds_tex", "# import fds2", "print('import fds')", "import os")) assertFalse(n, s.uses(n))
        val r = s.offer("/ws", "a.py", null); assertEquals("a.py", s.take(r)!!.main); assertEquals(null, s.take(r))
    }
}
