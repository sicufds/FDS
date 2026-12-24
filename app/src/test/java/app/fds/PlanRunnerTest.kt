package app.fds

import app.fds.core.plan.PlanRunner
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanRunnerTest {
    /** 一部假手机：记下调用，屏幕文字可以改。 */
    private class FakePhone {
        var screen = listOf("桌面")
        val calls = ArrayList<String>()
        var failTap = ""
        fun call(tool: String, a: JsonObject): String {
            calls.add(tool)
            return when (tool) {
                "screen.read" -> """{"ok":true,"data":{"texts":[""" + screen.joinToString(",") { "\"" + it + "\"" } + "]}}"
                "device.list_apps" -> """{"ok":true,"data":{"apps":[{"label":"计算器","package":"com.x.calc"}]}}"""
                "device.open_app" -> { screen = listOf("AC", "0"); """{"ok":true,"data":{}}""" }
                "screen.tap_keys" -> { screen = listOf("AC", "12×13", "156"); """{"ok":true,"data":{}}""" }
                "screen.tap" -> {
                    val t = (a["text"] as? JsonPrimitive)?.contentOrNull ?: ""
                    if (t == failTap) """{"ok":false,"code":"target_not_found","message":"no visible element with that text"}"""
                    else { screen = screen - t; """{"ok":true,"data":{}}""" }
                }
                "screen.read_image" -> """{"ok":true,"data":{"items":[{"n":0,"text":"23×47"},{"n":1,"text":"1,081"},{"n":2,"text":"7"}]}}"""
                else -> """{"ok":true,"data":{}}"""
            }
        }
    }

    private fun plan(s: String) = Json.parseToJsonElement(s) as JsonObject
    private fun str(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.contentOrNull

    @Test fun calculatorPlanRunsWithoutAskingModel() {
        val p = FakePhone()
        val r = PlanRunner(p::call, sleep = {}).run(plan("""{"goal":"12×13","steps":[
            {"do":"open","app":"计算器"},
            {"do":"keys","keys":["AC","1","2","×","1","3","="]},
            {"do":"read","pattern":"(\\d+)\\s*$","into":"r"}],
            "answer":"计算器上显示 {r}"}"""))
        assertEquals("true", str(r, "ok"))
        assertEquals("计算器上显示 156", str(r, "answer"))
        assertTrue(p.calls.containsAll(listOf("device.list_apps", "device.open_app", "screen.tap_keys")))
    }

    @Test fun failureSaysWhereAndShowsScreen() {
        val p = FakePhone(); p.failTap = "确定"
        val r = PlanRunner(p::call, sleep = {}).run(plan("""{"steps":[{"do":"open","app":"计算器"},{"do":"tap","target":"确定"}]}"""))
        assertEquals("false", str(r, "ok"))
        assertEquals("2", str(r, "failed_step"))
        assertTrue(str(r, "screen_now")!!.contains("AC"))
        // tap 默认重试一次
        assertEquals(2, p.calls.count { it == "screen.tap" })
    }

    @Test fun popupBranchAndOptionalStep() {
        val p = FakePhone(); p.screen = listOf("跳过", "首页"); p.failTap = "不存在"
        val r = PlanRunner(p::call, sleep = {}).run(plan("""{"steps":[
            {"do":"if_seen","text":"跳过","then":[{"do":"tap","target":"跳过"}]},
            {"do":"tap","target":"不存在","optional":true},
            {"do":"assert","any":["首页"]}]}"""))
        assertEquals("true", str(r, "ok"))
        assertTrue(!p.screen.contains("跳过"))
    }

    @Test fun assertFailsButExpectOnlyNotes() {
        val p = FakePhone()
        val soft = PlanRunner(p::call, sleep = {}).run(plan("""{"steps":[{"do":"expect","any":["没有这个"],"timeout":1}]}"""))
        assertEquals("true", str(soft, "ok"))
        val hard = PlanRunner(p::call, sleep = {}).run(plan("""{"steps":[{"do":"assert","any":["没有这个"],"timeout":1}]}"""))
        assertEquals("false", str(hard, "ok"))
    }

    @Test fun readFallsBackToScreenshotText() {
        val p = FakePhone(); p.screen = listOf("AC", "7", "8")  // 自绘显示屏：读屏只有按钮
        val r = PlanRunner(p::call, sleep = {}).run(plan("""{"steps":[{"do":"read","pattern":"(?m)^([\\d,.]{2,})$","into":"r"}],"answer":"显示 {r}"}"""))
        assertEquals("显示 1,081", str(r, "answer"))
        assertTrue("screen.read_image" in p.calls)
    }

    @Test fun cannotNestPlans() {
        val r = PlanRunner(FakePhone()::call, sleep = {}).run(plan("""{"steps":[{"do":"call","tool":"plan.run","args":{}}]}"""))
        assertEquals("false", str(r, "ok"))
    }
}
