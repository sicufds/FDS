package app.fds

import app.fds.core.ai.AgentLoop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortDescTest {
    @Test fun keepsFirstSentence() {
        assertEquals("打开网页。", AgentLoop.shortDesc("打开网页。只支持 http 和 https。"))
        assertEquals("短说明", AgentLoop.shortDesc("短说明"))
        val long = "很".repeat(300)
        assertTrue(AgentLoop.shortDesc(long).length <= 101)
    }
}
