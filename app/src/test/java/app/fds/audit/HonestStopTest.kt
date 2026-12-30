package app.fds.audit

import app.fds.Checkpoint
import app.fds.Later
import app.fds.LogTasks
import app.fds.PersonaGuard
import app.fds.core.plan.PlanRunner
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

/** 1.9.351：1.9.348 复审里「没看见当成看见、没做成当成做成」的几条。 */
class HonestStopTest {
    private val calls = ArrayList<String>()
    private fun run(plan: String, screen: () -> String): JsonObject { calls.clear()
        return PlanRunner({ t, _ -> calls.add(t); if (t.startsWith("screen.read")) screen() else """{"ok":true,"data":{}}""" }, sleep = {}).run(Json.parseToJsonElement(plan).jsonObject) }
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private val blind = """{"ok":false,"code":"execution_failed","message":"暂不可用"}"""
    private fun shows(t: String) = """{"ok":true,"data":{"texts":["$t"]}}"""

    @Test fun notSeeingIsNotTheSameAsNotThere() {
        val p = """{"steps":[{"do":"if_seen","text":"上传成功","then":[{"do":"set","var":"r","value":"ok"}],"else":[{"do":"set","var":"r","value":"retry"}]}]}"""
        fun r(s: String) = run(p) { s }.let { it["vars"]?.jsonObject?.s("r") }
        assertEquals("ok", r(shows("上传成功"))); assertEquals("retry", r(shows("上传中"))); assertNull("没能看，两边都不走", r(blind))
        assertEquals("false", run("""{"steps":[{"do":"read","into":"x"}]}""") { blind }.s("ok")); assertEquals("false", run("""{"steps":[{"do":"expect","any":["甲"]}]}""") { blind }.s("ok"))
        val seen = run("""{"steps":[{"do":"read","into":"x"}]}""") { shows("156") }; assertEquals("156", seen["vars"]!!.jsonObject.s("x"))
    }

    @Test fun aWrongPlanDoesNothingAtAll() {
        fun bad(steps: String, at: String) { val r = run("""{"steps":[$steps]}""") { shows("准备中") }; assertEquals(steps, "false", r.s("ok")); assertEquals(steps, at, r.s("failed_step")); assertEquals("0", r.s("steps_done")); assertTrue("一步都不能做：$calls", calls.none { !it.startsWith("screen.read") }) }
        bad("""{"do":"back"},{"do":"assert"}""", "2"); bad("""{"do":"back"},"tap"""", "2"); bad("""{"do":"back"},{"do":"wait","text":"好","until":"x"}""", "2")
        bad("""{"do":"back"},{"do":"loop","steps":[{"do":"back"},{"do":"tap"}]}""", "2.2"); bad("""{"do":"back"},{"do":"飞"}""", "2"); bad("""{"do":"if_seen","text":""}""", "1")
        // text 写法照样核对，不是空条件
        assertEquals("false", run("""{"steps":[{"do":"assert","text":"已完成"}]}""") { shows("准备中") }.s("ok")); assertEquals("true", run("""{"steps":[{"do":"assert","text":"已完成"}]}""") { shows("已完成") }.s("ok"))
        val half = run("""{"steps":[{"do":"assert","any":["无"]}]}""") { shows("有") }; assertEquals("0", half.s("steps_done")); assertEquals("1", half.s("steps_tried"))
    }

    @Test fun theWholeOrderSurvivesEveryHop() {
        val tail = "最后：只预览，等待确认"; val g = "整理".repeat(900) + tail
        assertTrue(tail in Checkpoint.begin(g, 0).goal); assertTrue(tail in Checkpoint.withGoal(Checkpoint.begin("旧", 0), g).goal); assertTrue(tail in Checkpoint.resumePrompt(Checkpoint.begin(g, 0)))
        assertTrue(tail in Later.goal(Later.parse(Later.encode(listOf(Later.Item(1, 0, "看进度", Checkpoint.whole(g))))).single(), 0))
        val long = Checkpoint.whole("字".repeat(5000)); assertTrue("截断要写明", "5000" in long && "先问用户" in long); assertEquals("短", Checkpoint.whole(" 短 "))
    }

    @Test fun namesInCodeAndPathsAreNotTheAssistant() {
        val t = "Lumi 已改好 docs/LumiCache.kt、LumiCache.kt 和 `Lumi`，见 https://a.b/Lumi 。\n```\nval a = \"♡♡\" // Lumi\n```\n露米完成♡♡"
        assertEquals("小宁 已改好 docs/LumiCache.kt、LumiCache.kt 和 `Lumi`，见 https://a.b/Lumi 。\n```\nval a = \"♡♡\" // Lumi\n```\n小宁完成♡", PersonaGuard.fix(t, "小宁"))
        assertEquals("他说「作为AI助手，好的」", PersonaGuard.fix("他说「作为AI助手，好的」", "小宁")); assertEquals("a\$1", PersonaGuard.fix("露米", "a\$1"))
    }

    @Test fun twoSecondsAreTwoSeconds() {
        for ((a, b) in listOf("03-31 23:59:59" to "04-01 00:00:01", "04-30 23:59:59" to "05-01 00:00:01", "12-31 23:59:59" to "01-01 00:00:01")) assertEquals(a, 2L, LogTasks.span(a, b))
        assertEquals(0L, LogTasks.span("05-01 00:00:05", "05-01 00:00:01")); assertEquals(3600L, LogTasks.span("02-29 01:00:00", "02-29 02:00:00"))
    }
}
