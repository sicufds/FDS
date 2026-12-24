package app.fds.core.cage

import app.fds.core.cage.CageNetworkPolicy.Account
import app.fds.core.cage.CageNetworkPolicy.Snapshot
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.cage.CageNetworkPolicy.Effect
import app.fds.core.cage.CageNetworkPolicy.Decision.*
import app.fds.core.cage.CageNetworkPolicy.Effect.*
import org.junit.Assert.*
import org.junit.Test

class CageNetworkPolicyTest {
    private val t = Snapshot("role1", Level.T, true, true, false)
    private val d = t.copy(effectiveLevel = Level.DPM)
    private fun decide(s: Snapshot, vararg effects: Effect) = CageNetworkPolicy.check(s, effects.toSet())

    @Test fun noWebReenable() {
        assertTrue(CageNetworkPolicy.blocksWebRequest(listOf("files", "web"), false))
        assertTrue(CageNetworkPolicy.blocksWebRequest(listOf("web"), false))
        assertFalse(CageNetworkPolicy.blocksWebRequest(listOf("files"), false))
        assertFalse(CageNetworkPolicy.blocksWebRequest(listOf("web"), true))
    }

    @Test fun independentSwitches() {
        val offline = d.copy(network = false)
        val private = d.copy(readNotifications = false)
        assertEquals(PASS_TO_CORE, decide(offline, READ_NOTIFICATION))
        assertEquals(DENY, decide(offline, NETWORK))
        assertEquals(DENY, decide(private, READ_NOTIFICATION))
        assertEquals(PASS_TO_CORE, decide(private, NETWORK))
        for (s in listOf(offline, private, d.copy(blocked = true))) {
            assertEquals(DENY, decide(s, FORWARD_NOTIFICATION))
        }
    }

    @Test fun specialGrantsAndFallback() {
        assertEquals(DENY, decide(t))
        for (level in listOf(Level.CHAT, Level.Z, Level.G))
            assertEquals(DENY, decide(t.copy(effectiveLevel = level, e3Subject = "role1"), SEND_NOTIFICATION))
        assertEquals(PASS_TO_CORE, decide(d, FORWARD_NOTIFICATION))
        assertEquals(LOCAL_E3_REQUIRED, decide(d.copy(effectiveLevel = Level.T), FORWARD_NOTIFICATION))
        assertEquals(LOCAL_E3_REQUIRED, decide(t.copy(uploadApproved = true, e3Subject = "role2"), SEND_NOTIFICATION))
        assertEquals(PASS_TO_CORE, decide(t.copy(e3Subject = "role1"), SEND_NOTIFICATION))
        assertEquals(DENY, decide(d, FORWARD_NOTIFICATION, UPLOAD))
        assertEquals(PASS_TO_CORE, decide(d.copy(uploadApproved = true), FORWARD_NOTIFICATION, UPLOAD))
    }

    @Test fun accountScope() {
        val a = Account("role1", "service", "account")
        val s = d.copy(e4 = setOf(a))
        val effects = setOf(USE_ACCOUNT, SEND_NOTIFICATION)
        assertEquals(LOCAL_E4_REQUIRED, CageNetworkPolicy.check(d, effects, a))
        assertEquals(PASS_TO_CORE, CageNetworkPolicy.check(s, effects, a))
        assertEquals(DENY, CageNetworkPolicy.check(s, effects, a.copy(subject = "role2")))
        assertEquals(LOCAL_E4_REQUIRED, CageNetworkPolicy.check(s, effects, a.copy(service = "other")))
        assertEquals(LOCAL_E4_REQUIRED, CageNetworkPolicy.check(s, effects, a.copy(account = "other")))
        assertEquals(DENY, CageNetworkPolicy.check(s, effects))
    }
}
