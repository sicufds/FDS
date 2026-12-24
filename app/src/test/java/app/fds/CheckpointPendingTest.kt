package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckpointPendingTest {
    @Test fun pendingSurvivesSaveAndIsClearedByStep() {
        var cp = Checkpoint.begin("整理下载文件夹", 1L)
        cp = Checkpoint.withPending(cp, "file.op：delete")
        val back = Checkpoint.parse(Checkpoint.toJson(cp))!!
        assertEquals("file.op：delete", back.pending)
        assertTrue(Checkpoint.resumePrompt(back).contains("可能已经做成了"))
        assertEquals("", Checkpoint.addStep(back, "删除 a.txt").pending)
    }

    @Test fun englishToolNamesCountAsSideEffects() {
        val cp = Checkpoint.addStep(Checkpoint.begin("x", 1L), "share.text：你好")
        assertEquals(1, Checkpoint.sideEffects(cp).size)
    }
}
