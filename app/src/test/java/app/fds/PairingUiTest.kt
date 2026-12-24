package app.fds

import app.fds.relay.ExternalPairing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PairingUiTest {
    @Test fun offByDefaultAndPretty() {
        assertFalse(ExternalPairing.current.enabled)
        assertNull(ExternalPairing.Off.newCode())
        assertEquals("ABCD2345", ExternalPairing.pretty("ABCD2345")) // 不加空格：用户会连空格一起输
    }
}
