package app.fds.core.cage

import app.fds.core.cage.CageNetworkPolicy.Decision
import app.fds.core.cage.CageNetworkPolicy.Effect
import app.fds.core.cage.CageNetworkPolicy.Level
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CageRecordTest {
    private val now = CageClock(7, 1000)
    private fun eff(r: CageRecord, legacy: Level = Level.Z, at: CageClock = now, owner: Boolean = false) = Cage.effective(r, legacy, at, owner)
    private fun snap(r: CageRecord?, legacy: Level = Level.Z, known: Boolean = true, net: Boolean = true, notif: Boolean = true, denied: Boolean = false, owner: Boolean = false) =
        Cage.snapshot("local:a", known, r, legacy, now, owner, net, notif, denied, false)

    @Test fun legacyNeverBecomesT() {
        assertEquals(listOf(Level.CHAT, Level.Z, Level.G, Level.G, Level.CHAT), listOf("CHAT", "ASK", "TRUSTED", "DELEGATE", "???").map { Cage.legacy(it) })
        assertEquals(Level.G, eff(CageRecord(), Level.G))
        assertEquals(Level.CHAT, eff(CageRecord(level = Level.T), Level.CHAT))
    }

    @Test fun expiryRebootAndUnknownBootFallBack() {
        val r = CageRecord(Level.T, boot = 7, deadline = 1500, fallback = Level.G)
        assertEquals(Level.T, eff(r, at = CageClock(7, 1499)))
        assertEquals(Level.G, eff(r, at = CageClock(7, 1500)))
        assertEquals(Level.G, eff(r, at = CageClock(8, 10)))
        assertEquals(Level.G, eff(r, at = CageClock(-1, 10)))
        assertEquals(Level.Z, eff(CageRecord(Level.G, 7, 1), at = now))
        assertEquals(Level.T, eff(CageRecord(Level.T), at = CageClock(99, 1)))
    }

    @Test fun dpmNeedsDeviceOwnerAndLosesE3ExemptionAfterFallback() {
        val r = CageRecord(Level.DPM, 7, 1500, Level.T)
        assertEquals(Level.T, eff(r)); assertEquals(Level.DPM, eff(r, owner = true))
        val send = setOf(Effect.NETWORK, Effect.SEND_NOTIFICATION)
        assertEquals(Decision.PASS_TO_CORE, CageNetworkPolicy.check(snap(r, owner = true), send))
        assertEquals(Decision.LOCAL_E3_REQUIRED, CageNetworkPolicy.check(snap(r), send))
        assertEquals(Decision.PASS_TO_CORE, CageNetworkPolicy.check(snap(r.copy(e3 = true)), send))
    }

    @Test fun brokenUnknownSuspendedAndDeniedAreClosed() {
        val open = setOf(Effect.NETWORK)
        assertEquals(Decision.PASS_TO_CORE, CageNetworkPolicy.check(snap(CageRecord()), open))
        for (s in listOf(snap(null), snap(CageRecord(), known = false), snap(CageRecord(suspended = true)), snap(CageRecord(), denied = true),
            snap(CageRecord(), legacy = Level.CHAT), snap(CageRecord(), net = false), snap(CageRecord(network = false)),
            snap(CageRecord(Level.G, fallback = Level.T))))
            assertEquals(Decision.DENY, CageNetworkPolicy.check(s, open))
        assertEquals(Decision.PASS_TO_CORE, CageNetworkPolicy.check(snap(CageRecord(network = false)), setOf(Effect.READ_NOTIFICATION)))
        assertEquals(Decision.DENY, CageNetworkPolicy.check(snap(CageRecord(), notif = false), setOf(Effect.READ_NOTIFICATION)))
    }

    @Test fun e3IsDormantBelowT() {
        val s = snap(CageRecord(Level.G, e3 = true))
        assertEquals(Decision.DENY, CageNetworkPolicy.check(s, setOf(Effect.SEND_NOTIFICATION)))
    }

    @Test fun e4BelongsToItsOwnSubject() {
        val s = snap(CageRecord(e4 = setOf("mail" to "bot")))
        assertEquals(setOf(CageNetworkPolicy.Account("local:a", "mail", "bot")), s.e4)
    }

    @Test fun strictRoundTrip() {
        val r = CageRecord(Level.T, 7, 1500, Level.G, false, false, true, true, setOf("api.a.com", Cage.PAIRED), setOf("b" to "2", "a" to "1"))
        val o = Cage.encode(r)
        assertEquals(r, Cage.decode(Json.parseToJsonElement(o.toString()).jsonObject))
        assertEquals(CageRecord(), Cage.decode(Cage.encode(CageRecord())))
        for (k in listOf("v", "boot", "fallback", "network", "notif", "suspended", "e3", "e3p", "e4")) assertNull(k, Cage.decode(JsonObject(o - k)))
        assertNull(Cage.decode(JsonObject(o + ("v" to JsonPrimitive(99)))))
        assertNull(Cage.decode(JsonObject(o + ("e3" to JsonPrimitive("true")))))
        assertNull(Cage.decode(JsonObject(o + ("level" to JsonPrimitive("ROOT")))))
        assertNull(Cage.decode(JsonObject(o + ("fallback" to JsonPrimitive("DPM")))))
    }

    @Test fun onlyLooseningNeedsConfirmation() {
        val base = CageRecord(Level.G, 7, 5000)
        fun w(n: CageRecord, o: CageRecord = base, legacy: Level = Level.Z) = Cage.widens(o, n, legacy, now, false)
        for (n in listOf(base.copy(level = Level.T), base.copy(deadline = 6000), base.copy(boot = -1, deadline = null), base.copy(e3 = true), base.copy(e3Providers = setOf("api.a.com")),
            base.copy(e4 = setOf("a" to "b")), base.copy(level = Level.DPM))) assertTrue("$n", w(n))
        for (n in listOf(base, base.copy(level = Level.Z, fallback = Level.CHAT), base.copy(deadline = 2000), base.copy(network = false),
            base.copy(suspended = true), CageRecord(Level.CHAT))) assertFalse("$n", w(n))
        assertTrue(w(base, base.copy(network = false))); assertTrue(w(base, base.copy(suspended = true)))
        // 到期后重新选同一级别也是放宽；旧权限压着没生效也要确认
        assertTrue(w(base.copy(deadline = 9000), base.copy(deadline = 500)))
        assertTrue(w(CageRecord(Level.T), CageRecord(Level.Z, fallback = Level.CHAT), Level.CHAT))
        assertTrue(Cage.needsIdentity(base, base.copy(level = Level.T))); assertTrue(Cage.needsIdentity(base, base.copy(e3 = true)))
        assertFalse(Cage.needsIdentity(CageRecord(), base))
    }

    @Test fun cloudForwardIsBoundToTheProviderAndSeparateFromOthers() {
        fun d(r: CageRecord, p: String?, e: Effect, owner: Boolean = false) = CageNetworkPolicy.check(
            Cage.snapshot("local:a", true, r, Level.Z, now, owner, true, true, false, false, p), setOf(e))
        val granted = CageRecord(Level.G, e3Providers = setOf("api.a.com"))
        for (l in listOf(Level.Z, Level.G, Level.T)) {
            val r = CageRecord(l, fallback = Level.CHAT, e3Providers = setOf("api.a.com"))
            assertEquals(Decision.PASS_TO_CORE, d(r, "API.a.com", Effect.FORWARD_TO_PROVIDER))
            // 云端档不能用来发给别人
            assertEquals(if (l == Level.T) Decision.LOCAL_E3_REQUIRED else Decision.DENY, d(r, "api.a.com", Effect.FORWARD_NOTIFICATION))
        }
        for (p in listOf("api.b.com", "evil-api.a.com", "", null)) assertEquals("$p", Decision.LOCAL_E3_CLOUD_REQUIRED, d(granted, p, Effect.FORWARD_TO_PROVIDER))
        // 他人档也不能代替云端档
        assertEquals(Decision.LOCAL_E3_CLOUD_REQUIRED, d(CageRecord(Level.T, e3 = true), "api.a.com", Effect.FORWARD_TO_PROVIDER))
        assertEquals(Decision.PASS_TO_CORE, d(CageRecord(Level.DPM), "api.a.com", Effect.FORWARD_TO_PROVIDER, owner = true))
        // 关掉联网或读取通知，两档都不行
        assertEquals(Decision.DENY, d(granted.copy(network = false), "api.a.com", Effect.FORWARD_TO_PROVIDER))
        assertEquals(Decision.DENY, d(granted.copy(readNotifications = false), "api.a.com", Effect.FORWARD_TO_PROVIDER))
        assertFalse(CageRecord(e3Providers = setOf("Not A Host")).valid)
        assertTrue(Cage.needsIdentity(CageRecord(), CageRecord(e3Providers = setOf("api.a.com"))))
    }
}
