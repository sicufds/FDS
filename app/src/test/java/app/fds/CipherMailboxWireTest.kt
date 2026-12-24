package app.fds

import app.fds.relay.CipherMailboxWire
import app.fds.relay.CipherMailboxHttpsTransport
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class CipherMailboxWireTest {
    @Test fun fixedBinaryEnvelopeAndBoundedSequences() {
        val wire = CipherMailboxWire
        assertArrayEquals(byteArrayOf(1,0,0,0,1,7,8),
            wire.sequence(wire.OFFER, 1, byteArrayOf(7,8)))
        val decoded = requireNotNull(wire.frame(byteArrayOf(4,0,0,0,1,7,8)))
        assertEquals(1L, decoded.sequence)
        assertArrayEquals(byteArrayOf(7,8), decoded.bytes)
        assertNull(wire.frame(byteArrayOf(4,0,0,0,1)))
        assertNull(wire.frame(byteArrayOf(4,0,0,0,0,1)))
        assertNull(wire.frame(byteArrayOf(4,0,0,4,1,1)))
        assertNull(wire.frame(ByteArray(65542).apply { this[0] = 4 }))
    }

    @Test fun httpsTransportRejectsUnapprovedUrlShapesAndShortToken() {
        val path = "/cipher-v1/" + "a".repeat(64)
        val token = "b".repeat(43)
        val urls = listOf("http://example.invalid$path", "https://user@example.invalid$path",
            "https://example.invalid$path?other=1", "https://example.invalid$path#fragment",
            "https://example.invalid/legacy")
        for (url in urls) {
            try {
                CipherMailboxHttpsTransport(url.toHttpUrl(), token).close()
                fail("invalid URL accepted")
            } catch (_: IllegalArgumentException) { }
        }
        try {
            CipherMailboxHttpsTransport(("https://example.invalid" + path).toHttpUrl(), "short").close()
            fail("short token accepted")
        } catch (_: IllegalArgumentException) { }
        val transport = CipherMailboxHttpsTransport(("https://example.invalid" + path).toHttpUrl(), token)
        transport.close()
        assertNull(transport.exchange(byteArrayOf(2)))
    }
}
