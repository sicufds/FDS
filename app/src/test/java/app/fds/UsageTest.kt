package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageTest {
    @Test fun oneCallLine() {
        val s = Usage.stepLine(2, Triple(1000L, 10L, 500L), Triple(15000L, 60L, 13000L))
        assertTrue(s.startsWith("第 2 次请求 AI"))
        assertTrue(s.contains("14,000") || s.contains("14000"))
        assertTrue(s.contains("1,500") || s.contains("1500"))
        assertEquals("", Usage.stepLine(1, Triple(5L, 5L, 0L), Triple(5L, 5L, 0L)))
    }
}
