package app.fds.update

import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ConfirmationWindowTest {
    private var now = 100L
    private var calls = 0
    private val action: () -> Unit = { calls++ }
    private fun fresh() = ConfirmationWindow("screen", action) { now }
    private val w = fresh()
    private fun begin(): Any {
        assertTrue(w.attach("screen"))
        return requireNotNull(w.begin())
    }

    @Test fun tokenCannotActAsAuthentication() {
        assertFalse(w.attach("foreign"))
        assertNull(w.begin())
        val attempt = begin()
        assertFalse(w.attach("screen"))
        assertNull(w.begin())
        assertNull(w.claim("screen"))
        assertNull(w.claim(Any()))
        requireNotNull(w.claim(attempt)).invoke()
        assertNull(w.claim(attempt))
        assertNull(w.close())
        assertEquals(1, calls)
    }

    @Test fun cancellationBeforeSystemCallbackIsFinal() {
        val attempt = begin()
        w.cancel()
        w.claim(attempt)?.invoke()
        w.cancel()
        assertSame(action, w.close())
        assertNull(w.close())
        assertEquals(0, calls)
    }

    @Test fun destroyedOrReplacedActivityCannotUseOldSuccess() {
        val old = begin()
        assertSame(action, w.close())
        val other = fresh()
        assertTrue(other.attach("screen"))
        val next = requireNotNull(other.begin())
        assertNull(w.claim(old))
        assertNull(other.claim(old))
        requireNotNull(other.claim(next)).invoke()
        assertEquals(1, calls)
    }

    @Test fun expiryRejectsBeforeAttachAndBeforePrompt() {
        val second = fresh()
        assertTrue(second.attach("screen"))
        now += ConfirmationWindow.TTL
        assertFalse(w.attach("screen"))
        assertNull(second.begin())
        assertSame(action, w.close())
        assertSame(action, second.close())
    }

    @Test fun expiredResultCannotRecoverIfClockChanges() {
        val attempt = begin()
        now += ConfirmationWindow.TTL
        assertNull(w.claim(attempt))
        now--
        assertNull(w.claim(attempt))
        assertSame(action, w.close())
    }

    @Test fun clockRollbackRevokesAttempt() {
        val attempt = begin()
        now--
        assertNull(w.claim(attempt))
        now++
        assertNull(w.claim(attempt))
    }

    @Test fun onlyOneConcurrentClaimCanWin() {
        val attempt = begin()
        val ready = CountDownLatch(2)
        val start = CountDownLatch(1)
        val contenders = List(2) {
            FutureTask {
                ready.countDown()
                check(start.await(5, TimeUnit.SECONDS))
                w.claim(attempt)
            }.also { Thread(it).start() }
        }
        try { assertTrue(ready.await(5, TimeUnit.SECONDS)) } finally { start.countDown() }
        contenders.mapNotNull { it.get(5, TimeUnit.SECONDS) }.forEach { it() }
        assertEquals(1, calls)
        assertNull(w.close())
    }
}
