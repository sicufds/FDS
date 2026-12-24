package app.fds

import app.fds.core.isolation.SingleFlightDeadline
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class SingleFlightDeadlineTest {
    @Test fun timeoutDoesNotReleaseRunningOperationOrStartReplacement() {
        val gate = SingleFlightDeadline(100)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val exited = CountDownLatch(1)
        val calls = AtomicInteger()
        try {
            try {
                gate.run {
                    calls.incrementAndGet()
                    entered.countDown()
                    try { release.await(5, TimeUnit.SECONDS) }
                    finally { exited.countDown() }
                }
                fail("timeout not enforced")
            } catch (_: SingleFlightDeadline.Unavailable) { }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            try { gate.run { calls.incrementAndGet() }; fail("replacement allowed") }
            catch (_: SingleFlightDeadline.Unavailable) { }
            assertEquals(1, calls.get())
        } finally { release.countDown() }
        assertTrue(exited.await(2, TimeUnit.SECONDS))
        // Worker releases the slot after exiting, never on caller timeout.
        var value: Int? = null
        for (i in 0 until 100) {
            try { value = gate.run { 7 }; break }
            catch (_: SingleFlightDeadline.Unavailable) { Thread.sleep(10) }
        }
        assertEquals(7, value)
    }

    @Test fun resultAndOperationExceptionArePreserved() {
        val gate = SingleFlightDeadline(2000)
        repeat(30) { assertEquals(42, gate.run { 42 }) }
        val second = SingleFlightDeadline(2000)
        try { second.run { throw IllegalArgumentException("invalid") }; fail("exception lost") }
        catch (e: IllegalArgumentException) { assertEquals("invalid", e.message) }
    }
}
