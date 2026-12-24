package app.fds

import app.fds.core.isolation.BrokerSessionGate
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class BrokerSessionGateTest {
    private var now = 100L
    private val uid = 99001
    private val host = 10123
    private fun gate(limit: Int = 3) = BrokerSessionGate(uid, host, { now }, 1000, limit)

    @Test fun callerIdentityAndSequenceAreBothRequired() {
        val g = gate()
        assertFalse(g.consume(host, 1))
        assertFalse(g.consume(uid + 1, 1))
        assertFalse(g.consume(uid, 0))
        assertTrue(g.consume(uid, 1))
        assertFalse(g.consume(uid, 1))
        assertTrue(g.consume(uid, 2))
        assertTrue(g.consume(uid, 3))
        assertFalse(g.consume(uid, 4))
    }

    @Test fun revocationAndDeadlineArePermanent() {
        val g = gate()
        assertTrue(g.live(uid))
        now += 1000
        assertFalse(g.live(uid))
        now = 100
        assertFalse(g.consume(uid, 1))
        val h = gate()
        h.close()
        assertFalse(h.live(uid))
    }

    @Test fun rollbackAndClockFailureCloseSession() {
        val g = gate()
        now = 200
        assertTrue(g.live(uid))
        now = 199
        assertFalse(g.live(uid))
        now = 201
        assertFalse(g.live(uid))
        var fail = false
        val h = BrokerSessionGate(uid, host, { if (fail) error("clock") else now }, 1000, 3)
        fail = true
        assertFalse(h.live(uid))
        fail = false
        assertFalse(h.live(uid))
    }

    @Test fun sameSequenceCannotBeConsumedByConcurrentThreads() {
        val g = gate()
        val start = CountDownLatch(1)
        val count = AtomicInteger()
        val threads = List(16) {
            Thread { start.await(); if (g.consume(uid, 1)) count.incrementAndGet() }
                .apply { start() }
        }
        start.countDown()
        threads.forEach { it.join() }
        assertEquals(1, count.get())
    }

    @Test fun unsafeConstructionRejected() {
        assertTrue(runCatching { BrokerSessionGate(host, host, { now }, 1000, 1) }.isFailure)
        assertTrue(runCatching { BrokerSessionGate(uid, host, { now }, 0, 1) }.isFailure)
        assertTrue(runCatching { BrokerSessionGate(uid, host, { now }, 120001, 1) }.isFailure)
        assertTrue(runCatching { BrokerSessionGate(uid, host, { now }, 1000, 257) }.isFailure)
    }
}
