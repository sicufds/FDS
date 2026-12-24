package app.fds.update

import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import app.fds.FdsApp
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.ToolCall
import app.fds.core.tool.ToolResult
import app.fds.tools.screen.guardedAction
import app.fds.tools.shizuku.ShizukuShell
import kotlinx.serialization.json.buildJsonObject
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.tools.screen.ScreenPrivacy
import app.fds.workerprotocol.WorkerIdentity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real confirmation Activity. No credentials, real input injection or privileged side effects. */
@RunWith(AndroidJUnit4::class)
class SensitiveInputTest {
    @Test fun activeConfirmationBlocksAutomationAndDismissesWithoutGrant() = withConfirmation {
        assertTrue(ScreenPrivacy.isProtected(it.packageName))
        assertFalse(ScreenPrivacy.requestReadIfNeeded("com.android.systemui"))
    }

    @Test fun registeredScreenRequestsDeniedAndAuditedDuringConfirmation() = withConfirmation { context ->
        val core = (context.applicationContext as FdsApp).core
        // Intentionally supply no target or content. Admission must reject before schema,
        // capability checks, approval UI or tool execution, even on an unprovisioned AVD.
        val args = buildJsonObject {}
        for (id in listOf("screen.read", "screen.tap", "screen.type_text", "screen.tap_point",
            "screen.swipe", "screen.tap_keys", "screen.back")) {
            assertNotNull(id, core.registry.get(id))
            val req = java.util.UUID.randomUUID().toString()
            val ordinary = core.coordinator.submit(ToolCall(req, id, args))
            val scoped = core.coordinator.submitScoped(id, args, { true }) { true }
            for (result in listOf(ordinary, scoped)) {
                assertTrue(id, result is ToolResult.Failure)
                val failure = result as ToolResult.Failure
                assertEquals(id, ErrorCodes.TARGET_NOT_ALLOWED, failure.code)
                assertTrue(id, failure.message.contains("本人确认"))
                val event = core.audit.events().single { it.requestId == failure.requestId }
                assertEquals(id, event.toolId)
                assertEquals("failure:" + ErrorCodes.TARGET_NOT_ALLOWED, event.outcome)
            }
        }
    }

    @Suppress("DEPRECATION")
    @Test fun lowerLevelInputAlsoRefused() = withConfirmation {
        // Detached node cannot affect a window. An unguarded performAction would
        // throw on this unsealed node. The shell sentinel has no side effects.
        val node = AccessibilityNodeInfo.obtain()
        try {
            assertFalse(node.guardedAction(AccessibilityNodeInfo.ACTION_CLICK))
            assertFalse(node.guardedAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle()))
        } finally { node.recycle() }
        val shell = ShizukuShell.run("true")
        assertEquals(-1, shell.first)
        assertTrue(shell.second.contains("本人确认"))
    }

    private fun withConfirmation(probe: (android.content.Context) -> Unit) {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        assertEquals(WorkerIdentity.HOST_TEST, context.packageName)
        val monitor = inst.addMonitor(SensitiveConfirmActivity::class.java.name, null, false)
        val calls = AtomicInteger()
        val results = AtomicInteger()
        val closed = CountDownLatch(1)
        val busy = CountDownLatch(1)
        try {
            inst.runOnMainSync {
                SensitiveConfirm.request(context, "安全测试", "测试期间无需确认", {
                    calls.incrementAndGet()
                    "unexpected"
                }) { results.incrementAndGet(); closed.countDown() }
            }
            val activity = requireNotNull(inst.waitForMonitorWithTimeout(monitor, 10000))
            try {
                inst.waitForIdleSync()
                assertTrue(confirmationGate.blocked())
                probe(context)
                assertTrue(confirmationGate.blocked())
                assertFalse(confirmationGate.input(false) { calls.incrementAndGet(); true })
                inst.runOnMainSync {
                    assertTrue(activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                    SensitiveConfirm.request(context, "重复测试", "", {
                        calls.incrementAndGet()
                        "unexpected"
                    }) { busy.countDown() }
                }
                assertTrue(busy.await(5, TimeUnit.SECONDS))
                assertTrue(confirmationGate.blocked())
                assertEquals(0, results.get())
            } finally { inst.runOnMainSync { activity.finish() } }
            assertTrue(closed.await(10, TimeUnit.SECONDS))
            inst.waitForIdleSync()
            assertFalse(confirmationGate.blocked())
            assertEquals(1, results.get())
            assertEquals(0, calls.get())
        } finally { inst.removeMonitor(monitor) }
    }
}
