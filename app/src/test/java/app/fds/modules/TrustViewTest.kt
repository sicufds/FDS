package app.fds.modules

import org.junit.Assert.*
import org.junit.Test

class TrustViewTest {
    @Test fun fingerprintGroups() {
        val h = "ab".repeat(32)
        val f = TrustView.fingerprint(h.uppercase())
        assertEquals(4, f.lines().size)
        assertEquals("abab abab abab abab", f.lines()[0])
        assertEquals("bad", TrustView.fingerprint("bad"))
    }

    @Test fun idsValidated() {
        assertEquals(listOf("fds.alice.notes", "fds.alice.game.*"), TrustView.parseIds("fds.alice.notes, fds.alice.game.*").first)
        assertNotNull(TrustView.parseIds("").second)
        assertNotNull(TrustView.parseIds("fds.official.x").second)
        assertNotNull(TrustView.parseIds("fds.*").second)
        assertNotNull(TrustView.parseIds("fds.alice.*").second)
        assertNotNull(TrustView.parseIds("Bad.Id").second)
    }

    @Test fun offIsOff() { assertFalse(ModuleTrust.current.ready); assertTrue(ModuleTrust.current.signers().isEmpty()) }
}
