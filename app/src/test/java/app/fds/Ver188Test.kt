package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver188Test {
    private fun s(t: String, st: String = "todo", note: String = "") = Projects.Step(t, "ai", st, note)

    @Test
    fun stepsCanBeReplannedAndMoved() {
        val old = listOf(s("写大纲", "done", "已定稿"), s("写第一章"))
        val fresh = listOf(Projects.parseStep("准备|ai: 写大纲"), Projects.parseStep("ai: 写人物小传"), Projects.parseStep("ai: 写第一章"))
        val m = Projects.mergeSteps(old, fresh)
        assertEquals(3, m.size)
        assertEquals("done", m[0].status)
        assertEquals("已定稿", m[0].note)
        assertEquals("准备", m[0].phase)
        assertEquals("todo", m[1].status)
        val list = mutableListOf(s("a"), s("b"), s("c"))
        assertTrue(Projects.move(list, 2, -1))
        assertEquals(listOf("a", "c", "b"), list.map { it.title })
        assertFalse(Projects.move(list, 0, -1))
        assertFalse(Projects.move(list, 2, 1))
    }

    @Test
    fun draftUsesAttachedFiles() {
        assertEquals("做一个魏玛共和国推演", Projects.titleFrom("做一个魏玛共和国推演。\n细节……"))
        assertEquals("新项目", Projects.titleFrom("  "))
        val p = Projects.Project("1", "魏玛", "做推演", mutableListOf(), "", kind = "general")
        val d = Projects.draftPrompt(p, listOf("设定.docx", "史料.pdf"))
        assertTrue(d.contains("设定.docx") && d.contains("read_file") && d.contains("set_steps"))
        assertFalse(Projects.draftPrompt(p, emptyList()).contains("read_file"))
        assertTrue(Projects.adjustPrompt(p, "拆细第 3 步").contains("拆细第 3 步"))
    }
}
