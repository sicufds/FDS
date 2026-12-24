package app.fds

import app.fds.tools.device.PhoneScriptSession
import app.fds.tools.device.PhoneScriptTool
import org.junit.Assert.*
import org.junit.Test

class PhoneScriptBoundaryTest {
    @Test fun onlyExplicitlyReviewedToolsAllowed() {
        for (id in listOf("screen.read", "screen.tap", "screen.read_image", "device.open_app", "ws.import")) {
            assertTrue(id, PhoneScriptTool.allowed(id))
        }
        for (id in listOf("screen.future_privileged_tool", "root.shell", "shizuku.force_stop",
            "device.open_link", "code.exec", "__say", "", "screen.")) {
            assertFalse(id, PhoneScriptTool.allowed(id))
        }
    }

    @Test fun boundedSerialAdmission() {
        var time = 0L
        val gate = PhoneScriptSession({ time }, { false }, 2, 100L)
        assertTrue(gate.enter())
        assertFalse(gate.enter())
        gate.leave()
        assertTrue(gate.enter())
        gate.leave()
        assertFalse(gate.enter())
        assertEquals(2, gate.calls())
    }

    @Test fun cancellationAndExpiryRejectNextCall() {
        var time = 10L
        var cancelled = false
        val gate = PhoneScriptSession({ time }, { cancelled }, 5, 100L)
        assertTrue(gate.enter())
        cancelled = true
        assertFalse(gate.live())
        gate.leave()
        assertFalse(gate.enter())
        cancelled = false
        time = 110L
        assertFalse(gate.enter())
        assertEquals(1, gate.calls())
    }

    @Test fun closedOrBrokenLifecycleFailsClosed() {
        var time = 10L
        val closed = PhoneScriptSession({ time }, { false }, 5, 100L)
        closed.close()
        assertFalse(closed.enter())
        val broken = PhoneScriptSession({ time }, { error("cancel status unavailable") }, 5, 100L)
        assertFalse(broken.enter())
        val clock = PhoneScriptSession({ time }, { false }, 5, 100L)
        time = 9L
        assertFalse(clock.enter())
    }
}
