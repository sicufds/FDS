package app.fds

import app.fds.core.ai.AgentLoop
import app.fds.core.ai.ChatBackend
import app.fds.core.command.FdsCommand
import app.fds.core.execution.InMemoryAuditSink
import app.fds.core.execution.RequestCoordinator
import app.fds.core.policy.PolicyEngine
import app.fds.core.policy.StaticCapabilityChecker
import app.fds.core.tool.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** 真机反馈（1.9.320）：让另一台手机回桌面，命令写错了，先问了用户、送过去才报错，然后停下，把整段结果摆给用户看。 */
class RemoteWordingTest {
    private class Remote(val ran: MutableList<String>, val fail: Boolean) : Tool {
        override val descriptor = ToolDescriptor("remote.run", 1, "让另一台手机执行", "x", buildJsonObject { put("type", "object"); put("properties", buildJsonObject {
            put("command", buildJsonObject { put("type", "string") }) }) }, RiskLevel.MEDIUM, emptySet(), ApprovalMode.ALWAYS, 5000, false)
        private fun c(a: JsonObject) = a["command"]!!.jsonPrimitive.content
        override fun describeAction(arguments: JsonObject) = "在另一台上执行：" + c(arguments)
        override fun problem(arguments: JsonObject) = FdsCommand({ _, _ -> false to "" }).problem(c(arguments))
        override fun execute(arguments: JsonObject): JsonObject { ran.add(c(arguments)); if (fail) throw ToolException(ErrorCodes.EXECUTION_FAILED, "「备用机」：与对方手机的连接已断开"); return buildJsonObject { put("text", "已回到桌面") } }
    }

    private class Got(val seen: List<String>, val asked: List<String>, val ran: List<String>, val out: String)
    private fun go(fail: Boolean, vararg commands: String): Got {
        val seen = ArrayList<String>(); val asked = ArrayList<String>(); val ran = ArrayList<String>()
        val backend = object : ChatBackend {
            override fun complete(messages: JsonArray, tools: JsonArray): JsonObject {
                seen.add(messages.toString()); val c = commands.getOrNull(seen.size - 1) ?: return buildJsonObject { put("content", "好") }
                return buildJsonObject { put("content", ""); put("tool_calls", JsonArray(listOf(buildJsonObject { put("id", "1"); put("function", buildJsonObject { put("name", "submit_plan"); put("arguments",
                    buildJsonObject { put("kind", "plan"); put("summary", "回桌面"); put("answer", "好了"); put("steps", buildJsonArray { add(buildJsonObject { put("do", "call"); put("tool", "remote.run"); put("args", buildJsonObject { put("command", c) }) }) }) }.toString()) }) }))) }
            }
        }
        val registry = ToolRegistry().apply { register(Remote(ran, fail)) }
        val c = RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), InMemoryAuditSink())
        val out = AgentLoop(registry, c, backend, { _, s -> asked.add(s); true }, v3 = true, rolePin = null).run("让备用机回到桌面")
        return Got(seen, asked, ran, out)
    }

    @Test fun aMisspelledCommandGoesBackToTheAiWithoutBotheringAnyone() {
        val r = go(false, "fds screen fly", "fds screen home")
        assertEquals("错的那条不问用户", 1, r.asked.size); assertEquals(listOf("fds screen home"), r.ran); assertEquals("好", r.out)
        assertTrue("原因要交给 AI", "没有「fly」" in r.seen[1])
    }

    @Test fun anUncertainStepStopsWithPlainWords() {
        val r = go(true, "fds screen home", "fds screen home")
        assertEquals("不确定的不能重做", 1, r.ran.size); assertTrue(r.out, "与对方手机的连接已断开" in r.out && "停在第 1 步" in r.out); assertFalse(r.out, "{" in r.out || "failed_step" in r.out)
    }

    @Test fun adbHabitsAreUnderstood() {
        val did = ArrayList<Pair<String, String>>(); val f = FdsCommand({ t, a -> did.add(t to a.toString()); true to """{"performed":true,"tapped":true}""" })
        for (s in listOf("fds input key KEYCODE_HOME", "fds input keyevent 3", "input keyevent HOME", "adb shell input keyevent KEYCODE_BACK", "fds input keyevent APP_SWITCH")) { assertNull(s, f.problem(s)); f.run(s) }
        assertEquals(listOf("home", "home", "home", "back", "recents"), did.map { Json.parseToJsonElement(it.second).jsonObject["action"]?.jsonPrimitive?.content ?: it.first.substringAfter('.') })
        for (s in listOf("fds input tap 540 1200", "fds input swipe 540 1600 540 600 300", "fds input text 你好", "fds screen home && fds screen read")) assertNull(s, f.problem(s))
        assertTrue("fds screen home" in f.problem("fds input key KEYCODE_POWER")!!); for (s in listOf("fds input", "fds input tap 5", "fds screen fly", "fds screen home && fds 乱写")) assertNotNull(s, f.problem(s))
    }
}
