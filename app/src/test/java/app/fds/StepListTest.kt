package app.fds

import app.fds.tools.device.StepList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StepListTest {
    private val base = listOf(StepList.Step("a"), StepList.Step("b"), StepList.Step("c"))

    @Test fun markAndNext() {
        var s = StepList.mark(base, 1, "done", "看到了")
        assertEquals(1, StepList.next(s))
        s = StepList.mark(s, 2, "doing", "")
        s = StepList.mark(s, 3, "doing", "")
        assertEquals("todo", s[1].state)
        assertEquals("doing", s[2].state)
        assertTrue(StepList.render(s).startsWith("✅ 1. a（看到了）"))
    }

    @Test fun jsonRoundTrip() {
        val s = StepList.mark(base, 2, "fail", "找不到按钮")
        val back = StepList.fromJson(StepList.toJson(s))
        assertEquals(3, back.size)
        assertEquals("fail", back[1].state)
        assertEquals("找不到按钮", back[1].note)
        assertTrue(StepList.fromJson("坏数据").isEmpty())
        assertEquals(-1, StepList.next(base.map { StepList.Step(it.text, "done") }))
    }
}
