package app.fds

import org.junit.Assert.assertEquals
import org.junit.Test

class AgentAvatarsTest {
    @Test fun keysAreSafeFileNames() {
        assertEquals("group_ab_c", AgentAvatars.safe("group_ab/c"))
        assertEquals("x", AgentAvatars.safe(""))
        assertEquals("___", AgentAvatars.safe("../"))
    }
}
