package app.fds

import app.fds.core.isolation.EmbeddedShellStartup.Failure
import app.fds.core.isolation.EmbeddedShellStartup.Phase
import app.fds.core.isolation.EmbeddedShellStartup.Snapshot
import org.junit.Assert.*
import org.junit.Test

class BridgeGuideTest {
    private fun s(p: Phase, f: Failure? = null, exit: Boolean = false) = Snapshot(p, f, exit)

    @Test fun neverClaimsProgressWithoutTransport() {
        for (p in Phase.values()) assertTrue(
            BridgeGuide.steps(s(p), wifi = true, wired = false).drop(3).all { it.mark == BridgeGuide.Mark.UNAVAILABLE })
    }

    @Test fun onlyProbeReadyCompletesAllAndIsNotAGrant() {
        for (p in Phase.values()) {
            val all = BridgeGuide.steps(s(p), wifi = true, wired = true).drop(3).all { it.mark == BridgeGuide.Mark.DONE }
            assertEquals(p == Phase.PROBE_READY, all)
        }
        assertTrue(BridgeGuide.status(s(Phase.PROBE_READY)).contains("不代表"))
    }

    @Test fun systemSwitchesAreNeverReportedAsDetected() {
        val m = BridgeGuide.steps(s(Phase.PROBE_READY), wifi = true, wired = true)
        assertEquals(BridgeGuide.Mark.MANUAL, m[1].mark)
        assertEquals(BridgeGuide.Mark.MANUAL, m[2].mark)
        assertEquals(BridgeGuide.Mark.NOW, BridgeGuide.steps(s(Phase.IDLE), wifi = false, wired = true)[0].mark)
    }

    @Test fun everyFailureHasItsOwnReasonAndPendingExitIsShown() {
        val texts = Failure.values().map { BridgeGuide.status(s(Phase.FAILED, it)) }
        assertEquals(texts.size, texts.toSet().size)
        assertTrue(BridgeGuide.status(s(Phase.REVOKED, exit = true)).contains("仍在退出"))
    }
}
