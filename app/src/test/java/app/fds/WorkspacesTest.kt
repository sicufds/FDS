package app.fds

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspacesTest {
    @Test fun defaultAgentIsMain() = assertEquals(Workspaces.MAIN, Workspaces.currentId())

    @Test fun agentIsCarriedAndRestored() {
        Workspaces.withAgent("写手") { assertEquals("写手", Workspaces.currentId()) }
        assertEquals(Workspaces.MAIN, Workspaces.currentId())
    }

    @Test fun remoteCallerIsRemote() = RemoteCaller.run { assertEquals(Workspaces.REMOTE, Workspaces.currentId()) }

    @Test fun safeNameStripsPathTricks() {
        val n = Workspaces.safeName("../etc")
        org.junit.Assert.assertTrue(n, '/' !in n && ".." !in n)
        assertEquals("语料微调", Workspaces.safeName("语料微调"))
    }
}
