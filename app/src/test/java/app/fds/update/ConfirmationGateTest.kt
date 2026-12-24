package app.fds.update

import app.fds.tools.screen.ScreenPrivacy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.FutureTask
import org.junit.Assert.*
import org.junit.Test

class ConfirmationGateTest {
    private val gate = ConfirmationGate()

    @Test fun reservedDeniesEveryInputAndStaleRelease() {
        assertTrue(gate.reserve("one"))
        assertFalse(gate.reserve("two"))
        assertFalse(gate.input(false) { fail("input ran"); true })
        assertNull(gate.beginInput())
        gate.release("two")
        assertTrue(gate.blocked())
        gate.release("one")
        assertTrue(gate.reserve("two"))
        gate.release("one")
        assertTrue(gate.blocked())
        gate.release("two")
        assertTrue(gate.input(false) { true })
    }

    @Test fun waitingCallerCannotReleaseAcceptedGestures() {
        val a = requireNotNull(gate.beginInput())
        val b = requireNotNull(gate.beginInput())
        gate.endInput(a)
        gate.endInput(a)
        assertFalse(gate.reserve("prompt"))
        gate.endInput(b)
        assertTrue(gate.reserve("prompt"))
    }

    @Test fun inputInFlightDeniesPromptEvenWhenInputFails() {
        val entered = CountDownLatch(1)
        val exit = CountDownLatch(1)
        val work = FutureTask {
            runCatching {
                gate.input(false) {
                    entered.countDown()
                    check(exit.await(5, TimeUnit.SECONDS))
                    error("simulated failure")
                }
            }.isFailure
        }
        Thread(work).start()
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertFalse(gate.reserve("prompt"))
        } finally { exit.countDown() }
        assertTrue(work.get(5, TimeUnit.SECONDS))
        assertTrue(gate.reserve("prompt"))
    }

    @Test fun whitelistAndReadOnlyExemptionsCannotOverrideConfirmation() {
        assertTrue(confirmationGate.reserve("test"))
        try {
            for (pkg in listOf("app.fds.android", "com.android.systemui", "com.android.settings", "android")) {
                assertTrue(ScreenPrivacy.isProtected(pkg))
                assertTrue(ScreenPrivacy.isReadProtected(pkg))
                assertFalse(ScreenPrivacy.blockedOnlyByWhitelist(pkg))
                assertFalse(ScreenPrivacy.requestIfNeeded(pkg))
                assertFalse(ScreenPrivacy.requestReadIfNeeded(pkg))
            }
        } finally { confirmationGate.release("test") }
    }
}
