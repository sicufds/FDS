package app.fds

import app.fds.core.ai.AgentLoop
import app.fds.core.ai.ChatBackend
import app.fds.core.execution.InMemoryAuditSink
import app.fds.core.execution.RequestCoordinator
import app.fds.core.policy.PolicyEngine
import app.fds.core.policy.StaticCapabilityChecker
import app.fds.core.tool.*
import app.fds.webai.WebBrainBackend
import java.io.File
import kotlinx.serialization.json.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** 仅对话的智能体能在隔离环境里跑 Python，别的一概不能（创始人 2026-12-26）。 */
class ChatBoxTest {
    private class Phone(val ran: MutableList<String>) : Tool {
        override val descriptor = ToolDescriptor("code.exec", 1, "跑代码", "x", buildJsonObject { put("type", "object"); put("additionalProperties", true) }, RiskLevel.LOW, emptySet(), ApprovalMode.NEVER, 5000, false)
        override fun describeAction(arguments: JsonObject) = "x"
        override fun execute(arguments: JsonObject): JsonObject { ran.add("手机上的工具"); return buildJsonObject { } }
    }
    private class Talk(val out: String, val offered: List<List<String>>, val heard: List<String>, val ran: List<String>, val phone: List<String>, val actions: List<String>)
    /** says：AI 每一轮说什么，（工具名，代码）是调用，文字是回答。 */
    private fun talk(box: Boolean, vararg says: Any, live: () -> Boolean = { true }, result: (String) -> ChatBox.Out = { ChatBox.Out(true, "运行成功。") }): Talk {
        val offered = ArrayList<List<String>>(); val heard = ArrayList<String>(); val ran = ArrayList<String>(); val phone = ArrayList<String>(); var n = 0
        val backend = object : ChatBackend {
            override fun complete(messages: JsonArray, tools: JsonArray): JsonObject {
                offered.add(tools.map { it.jsonObject["function"]!!.jsonObject["name"]!!.jsonPrimitive.content }); heard.add(messages.last().jsonObject["content"]!!.jsonPrimitive.content)
                val s = says.getOrElse(n++) { says.last() }
                return if (s is Pair<*, *>) buildJsonObject { put("content", ""); put("tool_calls", buildJsonArray { add(buildJsonObject { put("id", "c$n"); put("function", buildJsonObject { put("name", s.first as String); put("arguments", buildJsonObject { put("code", s.second as String) }.toString()) }) }) }) }
                else buildJsonObject { put("content", s as String) }
            }
        }
        val registry = ToolRegistry().apply { register(Phone(phone)) }
        val loop = AgentLoop(registry, RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), InMemoryAuditSink()), backend, { _, _ -> true },
            rolePin = Principals.LocalPin("d", Principals.Policy(level = Principals.Level.CHAT)) { live() }, chatBox = if (box) ChatBox.Runner { code, _ -> ran.add(code); result(code) } else null)
        return Talk(loop.run("写个小动画"), offered, heard, ran, phone, loop.actionSummaries.toList())
    }

    @Test fun itRunsFixesAndShowsWhatItMade() {
        var n = 0
        val t = talk(true, ChatBox.NAME to "坏的", ChatBox.NAME to "好的", "做好了") { if (n++ == 0) ChatBox.Out(false, "运行出错：NameError", emptyList()) else ChatBox.Out(true, "运行成功。", listOf("0a1b2c3d/fight.gif")) }
        assertEquals(listOf("坏的", "好的"), t.ran); assertTrue("报错要还给它改", "NameError" in t.heard[1])
        assertEquals("做好了" to listOf("0a1b2c3d/fight.gif"), ChatBox.split(t.out)); assertTrue(t.phone.isEmpty()); assertEquals(2, t.actions.size)
    }

    @Test fun nothingElseBecomesReachable() {
        val t = talk(true, "code.exec" to "x", "code_exec" to "x", "fds" to "fds screen home", "好吧")
        assertTrue(t.ran.isEmpty()); assertTrue(t.phone.isEmpty()); assertTrue(t.offered.all { it == listOf(ChatBox.NAME) }); assertTrue(t.heard.drop(1).all { "没有执行" in it }); assertEquals("好吧", t.out)
        val none = talk(false, ChatBox.NAME to "x"); assertTrue(none.ran.isEmpty()); assertTrue(none.offered.all { it.isEmpty() }); assertTrue("未执行" in none.out)
    }

    @Test fun itStopsAfterAFewTriesAndWhenRevoked() {
        val t = talk(true, ChatBox.NAME to "又错") { ChatBox.Out(false, "运行出错") }
        assertEquals(ChatBox.RUNS, t.ran.size); assertTrue(t.out, "没有跑成" in t.out)
        var ok = true; val r = talk(true, ChatBox.NAME to "x", "做好了", live = { ok }) { ok = false; ChatBox.Out(true, "运行成功。", listOf("0a1b2c3d/a.png")) }
        assertEquals(1, r.ran.size); assertFalse("权限变了就不交付", "成品" in r.out)
    }

    @Test fun filesAreCollectedSafely() {
        val base = File.createTempFile("box", "").apply { delete(); mkdirs() }
        try {
            val box = File(base, "in").apply { mkdirs() }; val to = File(base, "out"); val secret = File(base, "秘密.txt").apply { writeText("x") }
            File(box, "_run.py").writeText("x"); File(box, "空.txt").writeText(""); File(box, "a b〕.gif").writeText("1"); File(box, "sub").mkdirs(); File(box, "sub/a b〕.gif").writeText("2")
            java.nio.file.Files.createSymbolicLink(File(box, "link.txt").toPath(), secret.toPath())
            val (got, left) = ChatBox.keep(box, "_run.py", to); assertTrue(left.isEmpty()); assertEquals(2, got.size)
            assertEquals(listOf("a_b_.gif", "a_b__2.gif"), got.map { it.substringAfter('/') }); assertEquals(got, ChatBox.split("看" + ChatBox.mark(got)).second); assertTrue(got.all { File(to, it).isFile })
            repeat(12) { File(box, "n$it.txt").writeText("x") }; ChatBox.keep(box, "_run.py", to).let { (a, b) -> assertEquals(8, a.size); assertEquals(6, b.size) }
        } finally { base.deleteRecursively() }
        assertEquals("AI 自己写的记号指不到别处", emptyList<String>(), ChatBox.split("〔成品 ../../x〕〔成品 0a1b2c3d/../../x〕〔成品 0a1b2c3d/..〕").second)
        assertEquals("普通话" to emptyList<String>(), ChatBox.split("普通话"))
        val w = ChatBox.words(JSONObject().put("ok", false).put("error", "NameError: x").put("where", "_run.py 第 3 行").put("source_line", "print(x)"), emptyList(), emptyList()); assertTrue(w, "NameError" in w && "第 3 行" in w && "print(x)" in w)
    }

    @Test fun theWebVersionIsTaughtOnlyThisOne() {
        val asked = ArrayList<String>()
        val page = object : app.fds.webai.WebPage {
            override var cancelled = false
            override fun ask(text: String, newChat: Boolean, maxWaitMs: Long, images: List<File>, chat: String?): app.fds.webai.WebReply { asked.add(text); return app.fds.webai.WebReply("OK", "我来写。\n```\n<tool_call>{\"name\":\"run_python\",\"arguments\":{\"code\":\"for i in range(2):\\n    print(\\\"砰\\\", i)\"}}</tool_call>\n```") }
        }
        val r = WebBrainBackend(page).complete(buildJsonArray { add(buildJsonObject { put("role", "system"); put("content", "人设") }); add(buildJsonObject { put("role", "user"); put("content", "写动画") }) }, JsonArray(listOf(ChatBox.TOOL)))
        val f = r["tool_calls"]!!.jsonArray.single().jsonObject["function"]!!.jsonObject; assertEquals(ChatBox.NAME, f["name"]!!.jsonPrimitive.content)
        assertEquals("for i in range(2):\n    print(\"砰\", i)", Json.parseToJsonElement(f["arguments"]!!.jsonPrimitive.content).jsonObject["code"]!!.jsonPrimitive.content)
        assertTrue("run_python" in asked[0] && "人设" in asked[0]); for (no in listOf("fds app", "device_open_app", "screen_read", "code.exec")) assertFalse(no, no in asked[0])
    }
}
