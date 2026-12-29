package app.fds

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver178Test {
    @Test
    fun terminalKeepsLinesAndSkipsDuplicates() {
        AiTerminal.clear()
        AiTerminal.add("call", "screen.tap {\"text\":\"7\"}")
        AiTerminal.add("weird", "x")
        AiTerminal.add("ok", "   ")
        AiTerminal.event("AI 请求：screen.tap {}")
        AiTerminal.event("screen.tap → 成功")
        AiTerminal.event("等待你批准：点 7")
        AiTerminal.event("交给「研究」角色（X）先查资料")
        val all = AiTerminal.all()
        assertEquals(3, all.size)
        assertEquals("sys", all[1].kind)
        assertEquals("sys", all[2].kind)
        assertTrue(AiTerminal.format(all[0]).contains("$ screen.tap"))
        AiTerminal.add("ai", "a".repeat(AiTerminal.MAX_TEXT + 50))
        assertTrue(AiTerminal.all().last().text.contains("后面还有 50 字"))
        repeat(AiTerminal.KEEP + 10) { AiTerminal.add("sys", "n$it") }
        assertEquals(AiTerminal.KEEP, AiTerminal.all().size)
        AiTerminal.clear()
    }

    @Test
    fun terminalFilters() {
        val ls = listOf("task", "ask", "ai", "call", "ok", "err", "sys").map { AiTerminal.Line(0L, it, "", it) }
        assertEquals(listOf("task", "call", "ok", "err"), terminalFilter(ls, "tools").map { it.kind })
        assertEquals(listOf("task", "ask", "ai"), terminalFilter(ls, "ai").map { it.kind })
        assertEquals(listOf("task", "err"), terminalFilter(ls, "err").map { it.kind })
        assertEquals(7, terminalFilter(ls, "all").size)
    }

    @Test
    fun failureHelpInPlainWords() {
        assertNull(failureHelp("算好了，是 896", null))
        val money = failureHelp("连接 AI 失败：余额不足", null)!!
        assertTrue(money.third)
        assertTrue(money.second.contains("充值"))
        val steps = failureHelp("已达到最大步数（30），已停止。", "screen.tap：失败（not_found）")!!
        assertFalse(steps.third)
        assertTrue(steps.first.contains("screen.tap"))
        val p1 = retryPrompt("打开计算器", "已达到最大步数", "screen.tap")
        val p2 = retryPrompt(p1, "任务跑了太久", null)
        assertEquals(1, Regex("【上次未完成】").findAll(p2).count())
        assertTrue(p2.startsWith("打开计算器"))
    }

    @Test
    fun recipeNameFailsAndOffSurviveJson() {
        val steps = listOf("screen.tap" to JsonObject(mapOf("text" to JsonPrimitive("7"))))
        val r = Recipes.Recipe("算一下", steps, 3, 1L, "算数", 1, true)
        val back = Recipes.parse(Recipes.toJson(listOf(r))).single()
        assertEquals("算数", back.label)
        assertEquals(1, back.fails)
        assertTrue(back.off)
        val old = Recipes.parse("[{\"g\":\"旧的\",\"u\":2,\"t\":5,\"s\":[]}]").single()
        assertEquals("旧的", old.label)
        assertFalse(old.off)
        val up = Recipes.update(listOf(r, old), "旧 的") { x -> Recipes.Recipe(x.goal, x.steps, x.uses, x.updated, "新名", 0, false) }
        assertEquals("新名", up[1].label)
        assertEquals("算数", up[0].label)
        assertEquals("暂无节省", Recipes.savedText(0))
        assertEquals("约 8000 token", Recipes.savedText(1))
        assertEquals("约 1.6 万 token", Recipes.savedText(2))
    }

    private fun proj(id: String, title: String, pinned: Boolean = false, archived: Boolean = false, kind: String = "story") =
        Projects.Project(id, title, "目标 " + title, mutableListOf(Projects.Step("a", "ai", "todo", "")), "", kind, pinned = pinned, archived = archived)

    @Test
    fun projectsSearchPinArchive() {
        val all = listOf(proj("1", "魏玛"), proj("2", "南北朝", pinned = true), proj("3", "旧存档", archived = true))
        assertEquals(listOf("2", "1"), Projects.arrange(all, "", false).map { it.id })
        assertEquals(listOf("3"), Projects.arrange(all, "", true).map { it.id })
        assertEquals(listOf("1"), Projects.arrange(all, "魏", false).map { it.id })
        assertEquals("2", Projects.active(all)?.id)
        assertNull(Projects.active(listOf(proj("9", "x", archived = true))))
        val back = Projects.fromJson(Projects.toJson(all[1]))
        assertNotNull(back)
        assertTrue(back!!.pinned)
        assertFalse(back.archived)
        val day = 86_400_000L
        val groups = Projects.byDay(listOf(Projects.Entry(day * 10 + 1000, "a"), Projects.Entry(day * 12 + 1000, "b"), Projects.Entry(day * 12 + 2000, "c")))
        assertEquals(2, groups.size)
        assertEquals(listOf("c", "b"), groups[0].second.map { it.text })
    }
}
