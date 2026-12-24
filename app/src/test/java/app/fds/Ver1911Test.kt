package app.fds

import org.junit.Assert.assertEquals
import org.junit.Test

class Ver1911Test {
    @Test
    fun processLabel() {
        assertEquals("过程 · 做了 12 步、说了 3 段", ChatView.processLabel(12, 3))
        assertEquals("过程 · 做了 2 步", ChatView.processLabel(2, 0))
        assertEquals("过程 · 说了 1 段", ChatView.processLabel(0, 1))
        assertEquals("💬 ", app.fds.core.ai.AgentLoop.THOUGHT)
    }
}
