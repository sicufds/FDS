package app.fds

import app.fds.core.ai.AgentLoop
import app.fds.core.ai.ToolGroups
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver193Test {
    @Test
    fun workspacePathsOnPhoneToolsGetAHint() {
        assertNotNull(AgentLoop.wsPathHint("fs.read", "files/exam/note.txt"))
        assertNotNull(AgentLoop.wsPathHint("ws.import", "files/exam/mod.zip"))
        assertNull(AgentLoop.wsPathHint("fs.read", "Download/a.txt"))
        assertNull(AgentLoop.wsPathHint("code.read", "files/a.txt"))
    }

    @Test
    fun exportTaskOpensCodeGroup() {
        assertEquals(ToolGroups.LEGACY, ToolGroups.groupOf("ws.export")?.id)  // 1.9.53：合并进 file.op
    }
}
