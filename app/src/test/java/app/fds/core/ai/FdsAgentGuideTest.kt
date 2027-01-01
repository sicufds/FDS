package app.fds.core.ai

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class FdsAgentGuideTest {
    @Test fun reservedTasksOnly() {
        for (task in listOf("", "导出文件", "解释 fds.help", "fds.unknown")) {
            assertNull(FdsAgentGuide.lookup(task, 36))
        }
    }

    @Test fun sectionsMatchFullGuide() {
        val full = FdsAgentGuide.lookup(" fds.help ", 36)!!
        val env = FdsAgentGuide.lookup("fds.environment", 36)!!
        val perm = FdsAgentGuide.lookup("fds.permissions", 36)!!
        assertEquals(36, env.getValue("environment").jsonObject.getValue("androidSdk").jsonPrimitive.int)
        assertFalse(env.containsKey("permissions"))
        assertFalse(perm.containsKey("environment"))
        assertEquals(full["environment"], env["environment"])
        assertEquals(full["permissions"], perm["permissions"])
        val switches = perm.getValue("permissions").jsonObject.getValue("switches").jsonArray
        val ask = switches.map { it.jsonObject }.filter { it.getValue("requestable").jsonPrimitive.boolean }
        assertEquals(setOf("files", "shizuku"), ask.map { it.getValue("id").jsonPrimitive.content }.toSet())
    }
}
