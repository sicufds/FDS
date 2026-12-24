package app.fds

import app.fds.webai.WebRich
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebRichTest {
    private val full70 = (1..70).joinToString("\n") { "print($it)" }

    @Test fun mergeFillsTruncatedCode() {
        val dom = "好的\nPython\n运行\n" + (1..36).joinToString("\n") { "print($it)" } + "\n完成"
        val api = "好的\n<box gap={1}>\n```python\n" + full70 + "\n```\n完成"
        val m = WebRich.merge(dom, api)
        assertTrue(m.contains("print(70)"))
        assertTrue(m.startsWith("好的\nPython"))
        assertTrue(m.endsWith("完成"))
        assertFalse(m.contains("<box"))
        assertEquals(70, Regex("print\\(").findAll(m).count())
    }

    @Test fun mergeRestoresIndentInToolCalls() {
        val raw = "<tool_call>{\"name\":\"code_exec\",\"arguments\":{\"code\":\"with open(f) as h:\\n    print(h)\"}}</tool_call>"
        val dom = "好的\n" + raw.replace("    ", " ") + "\n完成"
        val m = WebRich.merge(dom, "开头 <grid>\n" + raw)
        assertTrue(m.contains("\\n    print(h)"))
        assertTrue(m.startsWith("好的\n<tool_call>"))
        assertTrue(m.endsWith("完成"))
        assertFalse(m.contains("<grid"))
    }

    @Test fun mergeLeavesCompleteTextAlone() {
        val dom = "a\n" + full70 + "\nb"
        assertEquals(dom, WebRich.merge(dom, "```\n" + full70 + "\n```"))
    }

    @Test fun mergeWithoutCodeIsDom() {
        val dom = "总销售额 770,815"
        assertEquals(dom, WebRich.merge(dom, "<grid columns={2}>总销售额 770,815</grid>"))
    }

    @Test fun stripsLayoutTags() {
        val raw = "搞定啦！\n\n<grid columns={2}>\n<grid-item>\n<caption>总销售额</caption>\n770,815 元\n</grid-item>\n</grid>\n完成"
        val s = WebRich.strip(raw)
        assertFalse(s.contains("<grid"))
        assertFalse(s.contains("caption"))
        assertTrue(s.contains("总销售额"))
        assertTrue(s.contains("770,815 元"))
    }

    @Test fun keepsCodeAndToolCalls() {
        val raw = "```html\n<caption>x</caption>\n```\n<tool_call>{\"name\":\"a\",\"arguments\":{\"t\":\"<grid>\"}}</tool_call>"
        assertEquals(raw, WebRich.strip(raw))
    }
}
