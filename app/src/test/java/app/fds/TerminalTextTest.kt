package app.fds

import app.fds.core.tool.ToolResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalTextTest {
    @Test fun secretsAreMasked() {
        val s = TerminalText.how("用 sk-abcdefghijklmnop 请求")
        assertFalse(s.contains("abcdefghijklmnop"))
    }
    @Test fun longIsCut() = assertTrue(TerminalText.how("x".repeat(500)).length <= 201)
    @Test fun failureShowsReason() =
        assertEquals("没成功：没有权限", TerminalText.outcome(ToolResult.Failure("r", "c", "没有权限")))
}
