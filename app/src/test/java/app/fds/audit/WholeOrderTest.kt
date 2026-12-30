package app.fds.audit

import app.fds.Groups
import app.fds.Later
import app.fds.core.plan.PlanRunner
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.9.347：用户交代的话要完整执行（体验清单 C02、C05、C06、C12、S03、T10）。 */
class WholeOrderTest {
    private val names = mapOf("a" to "小宁", "b" to "小宁老师", "c" to "画师")
    private val all = listOf("a", "b", "c")

    @Test fun theNewestMessageIsPassedWhole() {
        val tail = "只预览，等待确认"
        val old = Groups.Msg(1, "user", "旧".repeat(900) + "旧尾"); val now = Groups.Msg(2, "user", "字".repeat(5000) + tail)
        val answer = Groups.Msg(3, "a", "答".repeat(3000) + "答尾")
        assertTrue(Groups.prompt("群", listOf(old, now), names, "a").contains(tail))
        val p = Groups.prompt("群", listOf(old, now, answer), names, "b")
        assertTrue(p.contains(tail) && p.contains("答尾")); assertFalse(p.contains("旧尾")); assertTrue(p.contains("后面 102 字已省略"))
    }

    @Test fun longerNameWins() {
        assertEquals(listOf("b"), Groups.responders("@小宁老师 看一下", all, names))
        assertEquals(listOf("b", "a"), Groups.responders("@小宁老师 @小宁 一起", all, names))
        assertEquals(listOf("b"), Groups.relayed("@小宁老师 接着做", all, names, "c", emptyList()))
        assertEquals(listOf("a"), Groups.responders("你好", all, names))
    }

    @Test fun deletingAMemberNamesTheNextHost() {
        val g = listOf(Groups.Group("1", "甲群", listOf("a", "c")), Groups.Group("2", "乙群", listOf("c", "a")), Groups.Group("3", "丙群", listOf("b")))
        val n = Groups.dropNote(g, "a") { names.getValue(it) }
        assertTrue(n.contains("「甲群」：改由「画师」主持")); assertTrue(n.contains("「乙群」：移出该成员")); assertFalse(n.contains("丙群"))
    }

    @Test fun laterKeepsWhoPromised() {
        assertEquals("c1", Later.parse(Later.encode(listOf(Later.Item(1, 1L, "n", "g", role = "c1")))).single().role)
        assertEquals("", Later.parse("[{\"id\":1,\"at\":1,\"note\":\"n\",\"goal\":\"g\"}]").single().role)
    }

    private fun wait(step: String): Pair<JsonObject, List<JsonObject>> {
        val calls = ArrayList<JsonObject>()
        val r = PlanRunner({ id, a -> if (id == "screen.wait_for") calls.add(a); "{\"ok\":true,\"data\":{\"met\":true,\"texts\":[]}}" }, sleep = {})
            .run(Json.parseToJsonElement("{\"steps\":[$step]}") as JsonObject)
        return r to calls
    }

    @Test fun waitUnderstandsTextAndRefusesUnknownConditions() {
        val (ok, c) = wait("{\"do\":\"wait\",\"text\":\"上传完成\",\"timeout\":30}")
        assertEquals("true", ok["ok"].toString()); assertEquals("\"上传完成\"", c.single()["appears"].toString())
        for (bad in listOf("{\"do\":\"wait\",\"until\":\"上传完成\"}", "{\"do\":\"wait\",\"text\":\"\"}")) {
            val (r, n) = wait(bad); assertEquals("false", r["ok"].toString()); assertEquals("\"wrong\"", r["kind"].toString()); assertTrue(n.isEmpty())
        }
        assertEquals(1, wait("{\"do\":\"wait\",\"timeout\":5}").second.size)
    }

    /** 每个开任务循环的地方都要接上暂停和补充。 */
    @Test fun localTasksListenToPauseAndSupplements() {
        val src = File("src/main/java/app/fds/AgentRunner.kt").readText()
        val local = src.substring(src.indexOf("private fun startLocal("), src.indexOf("private fun localModelFile"))
        for (x in listOf("pollSupplement = { supplements.poll() }", "waitIfPaused = { waitWhilePaused() }", "isPaused = { paused }", "liveBackends.add(brain)")) assertTrue(x, x in local)
    }
}
