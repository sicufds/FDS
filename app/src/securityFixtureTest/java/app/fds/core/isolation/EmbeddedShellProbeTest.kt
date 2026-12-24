package app.fds.core.isolation

import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream

/** B2.0: no actual device operation; only a fixed handshake and stop over an OS-authenticated socket. */
@RunWith(AndroidJUnit4::class)
class EmbeddedShellProbeTest {
    @Test fun shellPeerIdentityAndStop() {
        val endpoint = InstrumentationRegistry.getArguments().getString("fdsBridgeProbeSocket")
        // Ordinary security workflows must not start any privileged service.
        assumeTrue(endpoint != null)
        requireNotNull(endpoint)
        assertTrue(endpoint.matches(Regex("fds-b2-[0-9a-f]{32}")))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("app.fds.android.securitytest", context.packageName)
        assertEquals(context.applicationInfo.uid, Process.myUid())
        assertNotEquals(2000, Process.myUid())
        LocalSocket().use { socket ->
            socket.connect(LocalSocketAddress(endpoint, LocalSocketAddress.Namespace.ABSTRACT))
            socket.soTimeout = 3000
            val peer = socket.peerCredentials
            assertEquals("Peer is not Android shell", 2000, peer.uid)
            assertTrue(peer.pid > 0)
            val input = DataInputStream(socket.inputStream)
            fun exchange(request: String, reply: String) {
                socket.outputStream.write(request.toByteArray(Charsets.US_ASCII))
                socket.outputStream.flush()
                val response = ByteArray(8)
                input.readFully(response)
                assertEquals(reply, String(response, Charsets.US_ASCII))
            }
            exchange("FDSHELLO", "FDSREADY")
            exchange("FDSSTOP!", "FDSBYE!!")
            assertEquals(-1, input.read())
        }
    }
}
