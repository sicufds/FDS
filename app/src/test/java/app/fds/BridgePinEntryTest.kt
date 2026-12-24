package app.fds

import app.fds.core.isolation.EmbeddedShellStartup.Phase
import app.fds.core.isolation.EmbeddedShellStartup.Snapshot
import org.junit.Assert.*
import org.junit.Test

class BridgePinEntryTest {
    private fun filled(s: String) = BridgePinEntry().apply { s.forEach { push(it) } }

    @Test fun keepsLeadingZerosAndHandsOverOnce() {
        val p = filled("004207")
        assertArrayEquals("004207".toCharArray(), p.take())
        assertEquals(0, p.size)
        assertNull(p.take())
    }

    @Test fun rejectsNonDigitsOverflowAndPartialCodes() {
        val p = filled("12345")
        assertFalse(p.push('a')); assertFalse(p.push('\uFF11'))
        assertNull(p.take()); assertEquals(5, p.size)
        assertTrue(p.push('6')); assertFalse(p.push('7'))
        p.pop(); assertEquals(5, p.size)
    }

    @Test fun clearLeavesNothingBehind() {
        val p = filled("123456"); p.clear()
        val f = BridgePinEntry::class.java.getDeclaredField("digits").apply { isAccessible = true }
        assertTrue((f.get(p) as CharArray).all { it == '\u0000' })
        filled("987654").let { it.take(); assertTrue((f.get(it) as CharArray).all { c -> c == '\u0000' }) }
    }

    @Test fun portRange() {
        assertEquals(37123, BridgePinEntry.port("37123")); assertEquals(1024, BridgePinEntry.port("1024"))
        for (bad in listOf("", "1023", "65536", "99999", "01234", "12a45", "123456")) assertNull(bad, BridgePinEntry.port(bad))
    }

    @Test fun staysUnwiredUntilAdapterIsApproved() {
        if (BuildConfig.APPLICATION_ID == "app.fds.android.securitytest" && BuildConfig.DEBUG) {
            assertTrue(BridgeControls.wired)
            return
        }
        assertFalse(BridgeControls.WIRED)
        for (p in Phase.values()) assertFalse(BridgeGuide.canBegin(Snapshot(p, null, false), BridgeControls.wired))
    }

    @Test fun cancelOnlyCoversPairingAndBeginWaitsForExit() {
        assertEquals(setOf(Phase.AWAITING_USER, Phase.PAIRING, Phase.PAIRED),
            Phase.values().filter { BridgeGuide.canCancel(Snapshot(it, null, false)) }.toSet())
        assertTrue(BridgeGuide.canBegin(Snapshot(Phase.REVOKED, null, false), true))
        assertFalse(BridgeGuide.canBegin(Snapshot(Phase.REVOKED, null, true), true))
        assertFalse(BridgeGuide.canBegin(Snapshot(Phase.PAIRING, null, false), true))
    }
}
