package app.fds

import app.fds.relay.LocalAuthorizationClock
import app.fds.relay.LocalGrantGate
import app.fds.relay.LocalPairingGate
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.*
import org.junit.Test

class LocalAuthorizationClockTest {
    private var now = 1000L
    private val key = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()
    private fun grant() = LocalGrantGate.Grant(key.public as ECPublicKey, setOf("screen.read"), 1300)

    @Test fun epochAdvancesWithElapsedTimeAndNeverRecoversFromRollback() {
        var elapsed = 5000L
        val clock = LocalAuthorizationClock(1000) { elapsed }
        assertEquals(1000L, clock.seconds())
        elapsed += 1999
        assertEquals(1001L, clock.seconds())
        elapsed--
        assertTrue(runCatching { clock.seconds() }.isFailure)
        elapsed += 5000
        assertTrue(runCatching { clock.seconds() }.isFailure)
    }

    @Test fun rollbackClosesGrantsAndPairing() {
        val gate = LocalGrantGate({ now }, "test")
        val pairing = LocalPairingGate({ now }, "test", gate)
        val id = requireNotNull(gate.approveLocally(grant()))
        assertNotNull(pairing.begin(key.public.encoded, setOf("screen.read"), 120))
        now += 10
        assertTrue(gate.isLive(id, "screen.read", now + 30))
        assertTrue(pairing.provedLocally().isEmpty())
        now -= 1
        assertFalse(gate.isLive(id, "screen.read", now + 30))
        assertNull(pairing.begin(key.public.encoded, setOf("screen.read"), 120))
        now += 50
        assertNull(gate.approveLocally(grant()))
        assertNull(pairing.begin(key.public.encoded, setOf("screen.read"), 120))
    }

    @Test fun clockFailureClearsLocalState() {
        var broken = false
        val gate = LocalGrantGate({ if (broken) error("test") else now }, "test")
        val id = requireNotNull(gate.approveLocally(grant()))
        broken = true
        assertTrue(gate.listLocally().isEmpty())
        broken = false
        assertFalse(gate.isLive(id, "screen.read", now + 30))
        assertNull(gate.approveLocally(grant()))
    }

    @Test fun emergencyClosePreventsNewGrantsAndPairings() {
        val gate = LocalGrantGate({ now }, "test")
        val pairing = LocalPairingGate({ now }, "test", gate)
        val id = requireNotNull(gate.approveLocally(grant()))
        assertNotNull(pairing.begin(key.public.encoded, setOf("screen.read"), 120))
        gate.closeLocally()
        pairing.closeLocally()
        assertFalse(gate.isLive(id, "screen.read", now + 30))
        assertTrue(gate.listLocally().isEmpty())
        assertNull(gate.approveLocally(grant()))
        assertNull(pairing.begin(key.public.encoded, setOf("screen.read"), 120))
    }

    @Test fun localViewAndRevokeAll() {
        val gate = LocalGrantGate({ now }, "test")
        val root = requireNotNull(gate.approveLocally(grant()))
        val child = requireNotNull(gate.approveChildLocally(root, grant()))
        val views = gate.listLocally().associateBy { it.id }
        assertEquals(2, views.size)
        assertEquals(root, views[child]?.parentId)
        assertEquals(64, views[root]?.fingerprint?.length)
        assertEquals(setOf("screen.read"), views[root]?.tools)
        gate.revokeAllLocally()
        assertTrue(gate.listLocally().isEmpty())
        assertFalse(gate.isLive(root, "screen.read", now + 30))
        assertFalse(gate.isLive(child, "screen.read", now + 30))
    }
}
