package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver179Test {
    @Test
    fun markdownCodeTableLinkHeading() {
        val src = "# 标题\n正文 **粗** 和 [链接](https://a.b/c)\n```kotlin\nval x = 1 ** 2\n```\n| 名字 | 数 |\n|---|:---:|\n| 甲 | 1 |\n- 一项\n---"
        val out = Md.render(src).text
        val lines = out.split('\n')
        assertEquals("标题", lines[0])
        assertEquals("正文 粗 和 链接", lines[1])
        assertEquals("val x = 1 ** 2", lines[2])
        assertEquals("名字  ·  数", lines[3])
        assertEquals("甲  ·  1", lines[4])
        assertEquals("• 一项", lines[5])
        assertEquals("────────", lines[6])
        assertEquals(7, lines.size)
        assertFalse(out.contains("```"))
        assertEquals("a\n\nb", Md.render("a\n\nb").text)
    }

    @Test
    fun doneLineReadsWell() {
        assertEquals("", doneLine(0, 0, 5000))
        assertEquals("用时 12 秒 · 问了 AI 1 次 · 没动手机", doneLine(1, 0, 12_400))
        assertEquals("用时 1 分 05 秒 · 问了 AI 3 次 · 用了 4 次工具", doneLine(3, 4, 65_000))
    }

    @Test
    fun terminalStatsCountThisRunOnly() {
        AiTerminal.clear()
        AiTerminal.add("ask", "old", now = 1_000L)
        AiTerminal.beginRun(10_000L)
        AiTerminal.add("ask", "q1", now = 10_100L)
        AiTerminal.add("call", "screen.tap {}", now = 11_000L)
        AiTerminal.add("ok", "{}", now = 12_000L)
        AiTerminal.add("ask", "q2", now = 13_000L)
        val s = AiTerminal.stats()
        assertEquals(2, s.first)
        assertEquals(1, s.second)
        assertEquals(3_000L, s.third)
        assertTrue(AiTerminal.stats(99_999L).first == 0)
        AiTerminal.clear()
    }
}
