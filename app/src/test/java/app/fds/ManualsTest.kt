package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualsTest {
    @Test fun attachesOnceOnFirstUse() {
        Manuals.put("测试细则A", "\n【测试细则A】先这样再那样", listOf("gh."))
        val shown = HashSet<String>()
        val first = Manuals.forTool("gh.pull", "{}", shown, "系统提示")
        assertTrue(first.contains("先这样再那样"))
        assertEquals("", Manuals.forTool("gh.push", "{}", shown, "系统提示"))
    }

    @Test fun notForOtherTools() {
        Manuals.put("测试细则B", "\n【测试细则B】内容", listOf("file.|收集箱"))
        val shown = HashSet<String>()
        assertEquals("", Manuals.forTool("file.read", "{\"path\":\"files/a\"}", shown, "").let { if (it.contains("测试细则B")) "x" else "" })
        assertTrue(Manuals.forTool("file.read", "{\"path\":\"收集箱:\"}", shown, "").contains("测试细则B"))
    }

    @Test fun skipsWhenAlreadyInPrompt() {
        Manuals.put("测试细则C", "\n【测试细则C】内容", listOf("calc."))
        assertEquals("", Manuals.forTool("calc.eval", "{}", HashSet(), "…【测试细则C】内容…").let { if (it.contains("测试细则C")) "x" else "" })
    }
}
