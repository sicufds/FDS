package app.fds.core.isolation

import app.fds.core.isolation.EmbeddedShellStartup.Phase
import app.fds.core.isolation.EmbeddedShellStartup.Failure
import org.junit.Assert.*
import org.junit.Test

class EmbeddedShellStartupTest {
    private var now = 100L
    private val flow = EmbeddedShellStartup { now }

    private fun begin() = requireNotNull(flow.beginFromUser())
    private fun start(): EmbeddedShellStartup.Attempt {
        val a = begin()
        assertTrue(flow.userConfirmedPairing(a))
        assertTrue(flow.pairingSucceeded(a))
        assertTrue(flow.userRequestedStart(a))
        return a
    }

    @Test fun noReadyUntilUserAndAuthenticatedProbe() {
        val a = begin()
        assertFalse(flow.probeAuthenticated(a))
        assertFalse(flow.userRequestedStart(a))
        assertNull(flow.beginFromUser())
        assertTrue(flow.userConfirmedPairing(a))
        assertFalse(flow.serviceConnected(a))
        assertTrue(flow.pairingSucceeded(a))
        assertEquals(Phase.PAIRED, flow.snapshot().phase)
        assertFalse(flow.probeAuthenticated(a))
        assertTrue(flow.userRequestedStart(a))
        assertTrue(flow.serviceConnected(a))
        assertEquals(Phase.AUTHENTICATING, flow.snapshot().phase)
        assertTrue(flow.probeAuthenticated(a))
        assertEquals(Phase.PROBE_READY, flow.snapshot().phase)
        assertTrue(flow.userRequestedStop(a))
        assertEquals(Phase.STOPPING, flow.snapshot().phase)
        assertTrue(flow.attemptTerminationConfirmed(a))
        assertEquals(Phase.STOPPED, flow.snapshot().phase)
        assertNotNull(flow.beginFromUser())
    }

    @Test fun cancelledPairingCannotReviveOrAffectNewAttempt() {
        val old = begin()
        assertTrue(flow.userConfirmedPairing(old))
        flow.revokeFromUser()
        assertEquals(Phase.REVOKED, flow.snapshot().phase)
        assertNull(flow.beginFromUser())
        assertTrue(flow.attemptTerminationConfirmed(old))
        val fresh = begin()
        assertFalse(flow.pairingSucceeded(old))
        assertFalse(flow.transportFailed(old, Failure.PAIRING_FAILED))
        assertEquals(Phase.AWAITING_USER, flow.snapshot().phase)
        assertTrue(flow.userConfirmedPairing(fresh))
    }

    @Test fun revokedServiceBlocksRestartUntilConfirmedExit() {
        val a = start()
        assertTrue(flow.serviceConnected(a))
        assertTrue(flow.probeAuthenticated(a))
        flow.revokeFromUser()
        assertEquals(Phase.REVOKED, flow.snapshot().phase)
        assertTrue(flow.snapshot().awaitingExit)
        assertFalse(flow.probeAuthenticated(a))
        assertNull(flow.beginFromUser())
        assertFalse(flow.attemptTerminationConfirmed(EmbeddedShellStartup.Attempt()))
        assertTrue(flow.attemptTerminationConfirmed(a))
        assertFalse(flow.snapshot().awaitingExit)
        assertNotNull(flow.beginFromUser())
    }

    @Test fun stopTimeoutCannotBeClaimedAsStopped() {
        val a = start()
        assertTrue(flow.userRequestedStop(a))
        now += 5_000
        assertEquals(Phase.FAILED, flow.snapshot().phase)
        assertEquals(Failure.STOP_UNCONFIRMED, flow.snapshot().failure)
        assertNull(flow.beginFromUser())
        assertTrue(flow.attemptTerminationConfirmed(a))
        assertNotNull(flow.beginFromUser())
    }

    @Test fun pairingDeadlineAndClockRollbackFailClosed() {
        val a = begin()
        now += 120_000
        assertFalse(flow.userConfirmedPairing(a))
        assertEquals(Phase.EXPIRED, flow.snapshot().phase)
        val fresh = begin()
        now--
        assertFalse(flow.userConfirmedPairing(fresh))
        assertEquals(Phase.EXPIRED, flow.snapshot().phase)
    }

    @Test fun authenticatedProbeHasShortIndependentLifetime() {
        val a = start()
        assertTrue(flow.serviceConnected(a))
        assertTrue(flow.probeAuthenticated(a))
        now += 30_000
        assertEquals(Phase.EXPIRED, flow.snapshot().phase)
        assertTrue(flow.snapshot().awaitingExit)
        assertNull(flow.beginFromUser())
        assertTrue(flow.attemptTerminationConfirmed(a))
        assertNotNull(flow.beginFromUser())
    }
}
