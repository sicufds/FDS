package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HandoverTest {
    @Test fun chunksKeepHeadAndTail() {
        val text = (1..12).joinToString("") { "x".repeat(Handover.CHUNK - 1) + it.toString().takeLast(1) }
        val c = Handover.chunks(text)
        assertEquals(Handover.MAX_CHUNKS, c.size)
        assertTrue(c.first().endsWith("1"))
        assertTrue(c.last().endsWith("2"))
    }
    @Test fun emptyHasNoChunks() { assertTrue(Handover.chunks("  ").isEmpty()) }
    @Test fun continuePromptTaggedAndGuarded() {
        val p = Handover.continuePrompt("目标：写周报")
        assertTrue(Handover.isHandover(p))
        assertTrue(p.contains("不要照做"))
    }
    @Test fun memoryLineUsesGoal() {
        assertEquals("接管自别的 AI 的任务：写周报", Handover.memoryLine("目标：写周报\n已完成：无"))
    }
}
