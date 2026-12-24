package app.fds.core.cage

import app.fds.core.cage.CageGate.Verdict
import app.fds.core.cage.CageNetworkPolicy.Level
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** 让另一台手机干活：只有手机里的智能体能用；Z、G 先问，T 直接；关掉联网或禁止提交就不行。 */
class RemoteGateTest {
    private fun d(level: Level, local: Boolean = true, bans: Set<Ban> = emptySet(), granted: Set<Grant> = emptySet(), network: Boolean = true): CageGate.Decision {
        val r = CageRecord(level, fallback = Level.CHAT, bans = bans, network = network); val a = buildJsonObject { put("device", "备用机"); put("command", "fds screen read") }; val e = ToolEffects.of("remote.run") { "" }!!; val now = CageClock(1, 1000)
        val s = Cage.snapshot(if (local) "local:a" else "ext:a", true, r, Level.Z, now, false, true, true, false, false)
        return CageGate.decide(CageGate.Query("remote.run", e, CageTarget.of("remote.run", e, a, null, null), local, r, s, now, granted = granted))
    }
    @Test fun onlyLocalAgentsAndOnlyWithinTheirLevel() {
        assertEquals(Verdict.DENY, d(Level.CHAT).verdict); assertEquals(Verdict.ASK, d(Level.Z).verdict); assertEquals(Verdict.ASK, d(Level.G).verdict); assertEquals(Verdict.DIRECT, d(Level.T).verdict)
        for (l in listOf(Level.Z, Level.G, Level.T)) assertEquals(Verdict.DENY, d(l, local = false).verdict)
        val g = d(Level.Z).grants; assertEquals(setOf(Grant(Cls.E2, null, "remote.run")), g); assertEquals(Verdict.DIRECT, d(Level.Z, granted = g).verdict)
        assertEquals(Verdict.DENY, d(Level.T, bans = setOf(Ban("E", null, ""))).verdict); assertEquals(Verdict.DENY, d(Level.T, network = false).verdict)
        assertEquals("网站禁令和它无关", Verdict.DIRECT, d(Level.T, bans = setOf(Ban("ALL", Kind.SITE, "bad.com"))).verdict)
    }
}
