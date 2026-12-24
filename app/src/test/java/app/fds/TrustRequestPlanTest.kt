package app.fds

import app.fds.core.ai.AgentLoop
import app.fds.core.ai.ChatBackend
import app.fds.core.execution.InMemoryAuditSink
import app.fds.core.execution.RequestCoordinator
import app.fds.core.policy.PolicyEngine
import app.fds.core.policy.StaticCapabilityChecker
import app.fds.core.tool.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** 真机反馈（1.9.284）：申请没弹窗就被退回，AI 却说「已经发出申请」。 */
class TrustRequestPlanTest {
    private class Ask(val granted: Boolean, val note: String) : Tool {
        override val descriptor = ToolDescriptor("trust.request", 1, "申请权限", "x", buildJsonObject { put("type", "object"); put("properties", buildJsonObject {
            put("reason", buildJsonObject { put("type", "string") }); put("apps", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }) }) }) },
            RiskLevel.LOW, setOf(Capability.LAUNCH_APPS), ApprovalMode.NEVER, 5000, true)
        override fun describeAction(arguments: JsonObject) = "申请"
        override fun execute(arguments: JsonObject) = buildJsonObject { put("granted", granted); put("note", note) }
    }

    private fun secondAsk(granted: Boolean, note: String): Pair<List<String>, String> {
        val seen = ArrayList<String>()
        val backend = object : ChatBackend {
            override fun complete(messages: JsonArray, tools: JsonArray): JsonObject {
                seen.add(messages.toString())
                return if (seen.size == 1) buildJsonObject {
                    put("content", "")
                    put("tool_calls", JsonArray(listOf(buildJsonObject { put("id", "1"); put("function", buildJsonObject { put("name", "submit_plan"); put("arguments",
                        """{"kind":"plan","summary":"申请","steps":[{"do":"call","tool":"trust.request","args":{"apps":["bilibili"],"reason":"用"}}],"answer":"我已经向你发出申请啦"}""") }) })))
                } else buildJsonObject { put("content", "好") }
            }
        }
        val registry = ToolRegistry().apply { register(Ask(granted, note)) }
        val c = RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(setOf(Capability.LAUNCH_APPS))), InMemoryAuditSink())
        val out = AgentLoop(registry, c, backend, { _, _ -> true }, v3 = true, rolePin = null).run("向我申请长期使用bilibili的授权")
        return seen to out
    }

    @Test fun refusedRequestReachesTheAi() {
        val (seen, out) = secondAsk(false, "没弹窗的原因")
        assertEquals("好", out); assertEquals(2, seen.size)
        assertTrue(seen.last().contains("没弹窗的原因")); assertTrue(seen.last().contains("答复作废"))
        assertFalse("事先写好的答复不能再当成结果", seen.last().contains("我已经向你发出申请啦"))
    }

    @Test fun grantedRequestShowsWhatTheUserActuallyGave() {
        val (seen, _) = secondAsk(true, "用户只授权了本次任务")
        assertTrue(seen.last().contains("用户只授权了本次任务"))
    }

    @Test fun planningSeesHowToAskForLongTerm() {
        val (seen, _) = secondAsk(true, "x")
        assertTrue(seen.first().contains("trust.request"))
    }

    @Test fun appsCanBeNamedTheWayTheUserSeesThem() {
        val apps = listOf("哔哩哔哩" to "tv.danmaku.bili", "bilibili HD" to "tv.danmaku.bilibilihd", "微信" to "com.tencent.mm", "微信读书" to "com.tencent.weread")
        fun f(s: String) = AccessRequest.appNamed(apps, s)
        assertEquals("com.tencent.mm", f("微信")); assertEquals("tv.danmaku.bili", f("tv.danmaku.bili")); assertEquals("com.tencent.weread", f("读书"))
        assertEquals("tv.danmaku.bilibilihd", f("bilibili")); assertNull(f("com.made.up")); assertNull(f("信")); assertNull(f(" "))
        fun ask(s: String) = AccessRequest.parse(buildJsonObject { put("apps", buildJsonArray { add(s) }) }) { f(it) }
        assertEquals(setOf("com.tencent.mm"), ask("微信").first!!.lists.apps)
        ask("com.made.up").let { assertNull(it.first); assertTrue(it.second.contains("device.list_apps")) }
    }
}
