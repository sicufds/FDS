package app.fds

import app.fds.core.ai.AgentLoop
import app.fds.core.ai.ToolGroups
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver191Test {
    @Test
    fun schemaGetsSmaller() {
        val s = Json.parseToJsonElement("""{"type":"object","properties":{"a":{"type":"string","maxLength":200},"n":{"type":"integer","minimum":1}},"additionalProperties":false}""")
        val out = AgentLoop.compactSchema(s).toString()
        assertFalse(out.contains("maxLength") || out.contains("additionalProperties"))
        assertTrue(out.contains("minimum") && out.contains("\"a\""))
    }

    @Test
    fun rareToolsAreGrouped() {
        assertEquals("phone", ToolGroups.groupOf("alarm.set")?.id)
        assertEquals("social", ToolGroups.groupOf("social.reply")?.id)
        assertTrue("phone" in ToolGroups.forText("明天七点叫我起床，设个闹钟"))
        assertTrue("social" in ToolGroups.forText("帮我回一下 QQ 消息"))
    }
}
