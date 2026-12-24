package app.fds.tools.device

import org.junit.Assert.*
import org.junit.Test

class PythonDeadlineTest {
    @Test fun expiredWriteCannotWinTheLastPoll() {
        var time = 20L
        val clock = PythonDeadline(100) { time }
        time = 119
        assertEquals(1L, clock.remaining())
        time++
        assertTrue(clock.expired())
        val text = clock.failure(false, clock.expired(), "任务已结束")
        assertTrue(text.contains("运行超时") && text.contains("任务已结束"))
        assertFalse(text.contains("撤回备份未完成"))
    }
    @Test fun cancelAndInterruptAreDifferent() {
        val clock = PythonDeadline(100) { 0 }
        assertEquals("已被你终止", clock.failure(true, true, "原因"))
        assertFalse(clock.failure(false, false, null).contains("超时"))
        assertFalse(clock.failure(false, true, "").contains("写入被拒"))
        assertFalse(clock.failure(false, true, "one\ntwo").contains('\n'))
    }

    @Test fun queuedCallbackAfterCompletionNeverDispatches() {
        val gate = PythonCallbackGate { true }
        gate.close()
        var dispatched = false
        assertNull(gate.runIfLive { dispatched = true; "secret" })
        assertFalse(dispatched)
    }

    @Test fun cancellationDuringCallbackDiscardsResultAndCannotRevive() {
        var permitted = true
        val gate = PythonCallbackGate { permitted }
        assertEquals("ok", gate.runIfLive { "ok" })
        assertNull(gate.runIfLive { permitted = false; "secret" })
        permitted = true
        assertFalse(gate.live())
        assertNull(gate.runIfLive { error("must not dispatch") })
    }

    @Test fun deadlineAndBrokenCancellationCheckFailClosed() {
        var time = 0L
        val clock = PythonDeadline(100) { time }
        val gate = PythonCallbackGate { !clock.expired() }
        time = 100
        assertNull(gate.runIfLive { error("expired callback") })
        val broken = PythonCallbackGate { error("unavailable") }
        assertFalse(broken.live())
    }
}
