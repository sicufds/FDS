package app.fds

import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolRegistry
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ToolRegistryDuplicateTest {
    private class Fake(id: String) : Tool {
        override val descriptor = ToolDescriptor(
            id, 1, id, "", JsonObject(emptyMap()), RiskLevel.LOW, emptySet(), ApprovalMode.NEVER, 1000, true
        )
        override fun describeAction(arguments: JsonObject) = id()
        override fun execute(arguments: JsonObject) = JsonObject(emptyMap())
        private fun id() = descriptor.id
    }

    @Test
    fun duplicateIdDoesNotCrashAndKeepsTheFirst() {
        val r = ToolRegistry()
        val first = Fake("x")
        r.register(first)
        r.register(Fake("x"))
        assertSame(first, r.get("x"))
        assertEquals(listOf("x"), r.duplicates)
    }
}
