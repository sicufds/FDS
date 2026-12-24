package app.fds

import app.fds.relay.ExternalPairing
import app.fds.relay.PairingModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingModelTest {
    private var now = 1_000_000L
    private class Fake : ExternalPairing {
        val conns = mutableListOf<ExternalPairing.Conn>()
        val pend = mutableListOf<ExternalPairing.Pending>()
        var next: Pair<String, Long>? = null
        override val enabled = true
        override fun newCode() = next
        override fun cancelCode() { next = null }
        override fun connections() = conns.toList()
        override fun pending() = pend.toList()
        override fun approve(context: android.content.Context, pendingId: String, onResult: (String) -> Unit) = Unit
        override fun deny(pendingId: String) { pend.removeAll { it.id == pendingId } }
        override fun revoke(id: String) { conns.removeAll { it.id == id } }
        override fun revokeAll() { conns.clear() }
    }
    private fun conn(id: String) = ExternalPairing.Conn(id, "AI-$id", 1, 2)

    @Test fun codeExpiresAndDisappears() {
        val f = Fake(); val m = PairingModel(f) { now }
        f.next = "ABCD2345" to now + 120_000
        m.generate()
        assertEquals(120L, m.secondsLeft())
        now += 120_000
        assertNull(m.liveCode()); assertNull(m.code)
    }

    @Test fun alreadyExpiredCodeIsNotShown() {
        val f = Fake(); val m = PairingModel(f) { now }
        f.next = "ABCD2345" to now - 1
        m.generate()
        assertNull(m.liveCode()); assertTrue(m.msg.isNotEmpty())
    }

    @Test fun expiredRequestDoesNotStartVerification() {
        val f = Fake(); val m = PairingModel(f) { now }
        f.pend += ExternalPairing.Pending("p1", "x", "chatgpt.com", "mcp")
        m.refresh()
        f.pend.clear() // 内核里已过期
        var started = false
        assertFalse(m.approve("p1") { started = true })
        assertFalse(started); assertTrue(m.pending.isEmpty()); assertTrue(m.msg.contains("过期"))
    }

    @Test fun approveResultRefreshesLists() {
        val f = Fake(); val m = PairingModel(f) { now }
        f.pend += ExternalPairing.Pending("p1", "x", "chatgpt.com", "mcp")
        m.refresh()
        assertTrue(m.approve("p1") { done -> f.pend.clear(); f.conns += conn("c1"); done("已允许") })
        assertEquals("已允许", m.msg); assertTrue(m.pending.isEmpty()); assertEquals(1, m.conns.size)
    }

    @Test fun revokeRefreshesImmediately() {
        val f = Fake(); val m = PairingModel(f) { now }
        f.conns += conn("a"); f.conns += conn("b")
        m.refresh(); val v = m.version
        m.revoke(m.conns[0])
        assertEquals(listOf("b"), m.conns.map { it.id }); assertTrue(m.version > v)
        m.revokeAll()
        assertTrue(m.conns.isEmpty()); assertEquals("已全部撤销", m.msg)
    }
}
