package app.fds

import app.fds.relay.CipherMailboxEndpoint
import org.junit.Assert.*
import org.junit.Test

class CipherMailboxEndpointTest {
    private var now = 1000L
    private val endpoint = CipherMailboxEndpoint { now }

    @Test fun outboundRetryUsesOriginalCiphertextAndWaitsForAck() {
        val raw = byteArrayOf(1, 2, 3)
        assertTrue(endpoint.queueOutbound(raw))
        raw[0] = 9
        val frame = requireNotNull(endpoint.outboundFrame())
        assertEquals(1L, frame.sequence)
        frame.bytes[1] = 9
        assertArrayEquals(byteArrayOf(1, 2, 3), endpoint.outboundFrame()!!.bytes)
        assertFalse(endpoint.queueOutbound(byteArrayOf(4)))
        assertTrue(endpoint.confirmOutbound(1))
        assertTrue(endpoint.confirmOutbound(1))
        assertNull(endpoint.outboundFrame())
        assertTrue(endpoint.queueOutbound(byteArrayOf(4)))
        assertEquals(2L, endpoint.outboundFrame()!!.sequence)
        assertTrue(endpoint.confirmOutbound(1))
        assertEquals(2L, endpoint.outboundFrame()!!.sequence)
        assertFalse(endpoint.confirmOutbound(3))
        assertFalse(endpoint.live())
    }

    @Test fun identicalInboundRetriesNeverFeedCiphertextTwice() {
        var count = 0
        val raw = byteArrayOf(1, 2)
        assertTrue(endpoint.receive(1, raw) {
            count++
            it[0] = 8
            true
        })
        assertTrue(endpoint.receive(1, raw) { count++; false })
        assertTrue(endpoint.receive(1, raw) { count++; false })
        assertEquals(1, count)
        assertFalse(endpoint.receive(1, raw) { count++; true })
        assertEquals(1, count)
        assertFalse(endpoint.live())
    }

    @Test fun conflictingOrOutOfOrderCiphertextTerminatesEndpoint() {
        assertTrue(endpoint.receive(1, byteArrayOf(7)) { true })
        assertFalse(endpoint.receive(1, byteArrayOf(8)) { fail("duplicate dispatched"); true })
        assertFalse(endpoint.receive(2, byteArrayOf(9)) { fail("closed dispatched"); true })
        val other = CipherMailboxEndpoint { now }
        assertFalse(other.receive(2, byteArrayOf(1)) { fail("gap dispatched"); true })
        assertFalse(other.live())
    }

    @Test fun failedOrReentrantAcceptanceCannotBeRetried() {
        assertFalse(endpoint.receive(1, byteArrayOf(1)) { throw IllegalStateException() })
        assertFalse(endpoint.receive(1, byteArrayOf(1)) { fail("retried after failure"); true })
        val other = CipherMailboxEndpoint { now }
        assertFalse(other.receive(1, byteArrayOf(1)) {
            assertFalse(other.receive(1, byteArrayOf(1)) { fail("reentrant"); true })
            true
        })
        assertFalse(other.live())
    }

    @Test fun timeoutsAndClockRollbackFailClosed() {
        assertTrue(endpoint.queueOutbound(byteArrayOf(1)))
        now += 29999
        assertNotNull(endpoint.outboundFrame())
        now++
        assertNull(endpoint.outboundFrame())
        val other = CipherMailboxEndpoint { now }
        repeat(5) {
            now += 20000
            assertTrue(other.receive((it + 1).toLong(), byteArrayOf(1)) { true })
        }
        now += 20000
        assertFalse(other.live())
        val rolled = CipherMailboxEndpoint { now }
        now--
        assertFalse(rolled.live())
        now += 1000
        assertFalse(rolled.live())
    }

    @Test fun combinedBudgetsAndCloseAreTerminal() {
        repeat(32) {
            val seq = (it + 1).toLong()
            assertTrue(endpoint.queueOutbound(ByteArray(65536)))
            assertTrue(endpoint.confirmOutbound(seq))
            assertTrue(endpoint.receive(seq, ByteArray(65536)) { true })
        }
        assertFalse(endpoint.queueOutbound(byteArrayOf(1)))
        assertFalse(endpoint.live())
        val other = CipherMailboxEndpoint { now }
        repeat(512) {
            val seq = (it + 1).toLong()
            assertTrue(other.queueOutbound(byteArrayOf(1)))
            assertTrue(other.confirmOutbound(seq))
            assertTrue(other.receive(seq, byteArrayOf(1)) { true })
        }
        assertFalse(other.receive(513, byteArrayOf(1)) { fail("over budget"); true })
        other.close()
        assertNull(other.outboundFrame())
    }
}
