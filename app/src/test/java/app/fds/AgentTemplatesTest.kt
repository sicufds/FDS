package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentTemplatesTest {
    @Test fun templatesAreValid() {
        assertEquals(AgentTemplates.ALL.size, AgentTemplates.ALL.map { it.id }.toSet().size)
        for (t in AgentTemplates.ALL) {
            assertTrue(t.tone in Options.TONES.indices && t.length in Options.LENGTHS.indices && t.initiative in Options.INITIATIVES.indices)
            assertTrue(t.skill.length <= PersonaStore.MAX_SKILL)
        }
        assertEquals("blank", AgentTemplates.byId("nope").id)
    }
}
