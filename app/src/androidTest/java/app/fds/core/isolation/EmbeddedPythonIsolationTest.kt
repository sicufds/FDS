package app.fds.core.isolation

import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.BuildConfig
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Synthetic tests only. Must also run on a fresh emulator before the companion is installed. */
@RunWith(AndroidJUnit4::class)
class EmbeddedPythonIsolationTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before fun enabledProfile() {
        assumeTrue(BuildConfig.FDS_EMBEDDED_PYTHON)
        assertEquals("app.fds.android.securitytest", context.packageName)
    }

    @Test fun pythonRunsWithoutCompanionOrDevicePermissions() {
        assertNull(EmbeddedPythonRuntime.evaluate(context, "print(1)"))
        val marker = File(context.filesDir, "fds-single-compute-canary")
        marker.writeText("synthetic canary")
        try {
            val result = requireNotNull(IsolatedComputeClient.runPython(context, """
                try:
                    open('test.txt')
                except NameError:
                    print('files blocked')
                try:
                    import socket
                except ImportError:
                    print('network blocked')
                total = 0
                for i in range(10):
                    total += i
                print(total)
            """.trimIndent()))
            assertTrue(result.ok)
            assertNotEquals(Process.myUid(), result.uid)
            assertEquals("files blocked\nnetwork blocked\n45", result.output.trim())
            assertFalse(result.truncated)
            assertEquals("synthetic canary", marker.readText())
        } finally { marker.delete() }
    }

    @Test fun pythonCoreRoleAdmissionWithoutCompanion() {
        app.fds.core.kernel.grant.Grants.store.revokePreview()
        val tool = ComputePythonTool(context)
        val registry = app.fds.core.tool.ToolRegistry().apply { register(tool) }
        val coordinator = app.fds.core.execution.RequestCoordinator(registry,
            app.fds.core.policy.PolicyEngine(app.fds.core.policy.StaticCapabilityChecker(emptySet())),
            app.fds.core.execution.InMemoryAuditSink())
        val pin = app.fds.Principals.LocalPin(app.fds.Characters.DEFAULT_ID, app.fds.Principals.Policy(
            mode = app.fds.Principals.Mode.DENY, apps = setOf("test.social"))) { true }
        val args = kotlinx.serialization.json.buildJsonObject {
            put("code", kotlinx.serialization.json.JsonPrimitive("""
                try:
                    import fds
                except ImportError:
                    print(10+20)
            """.trimIndent()))
        }
        assertTrue(runCatching { tool.execute(args) }.isFailure)
        app.fds.Workspaces.withAgent(app.fds.Workspaces.MAIN) {
            val denied = coordinator.submit(app.fds.core.tool.ToolCall("embedded-no-role", "compute.python", args))
            assertTrue(denied is app.fds.core.tool.ToolResult.Failure)
            val result = coordinator.submit(app.fds.core.tool.ToolCall("embedded-local-role", "compute.python", args), pin)
            assertTrue(result.toString(), result is app.fds.core.tool.ToolResult.Success)
            val data = (result as app.fds.core.tool.ToolResult.Success).data
            assertEquals("30", (data["output"] as kotlinx.serialization.json.JsonPrimitive).content.trim())
            assertEquals("embedded_isolated_uid_compute_test", (data["environment"] as kotlinx.serialization.json.JsonPrimitive).content)
            // Even when the companion is installed in the second CI pass, an unsupported
            // module must fail here rather than succeed via the full CPython worker.
            val unsupported = kotlinx.serialization.json.buildJsonObject {
                put("code", kotlinx.serialization.json.JsonPrimitive("import statistics\nprint(statistics.mean([1, 2, 3]))"))
            }
            val failed = coordinator.submit(app.fds.core.tool.ToolCall("embedded-no-fallback", "compute.python", unsupported), pin)
            assertTrue(failed is app.fds.core.tool.ToolResult.Failure)
        }
    }

    @Test fun pythonFixedHeapAndOutputBound() {
        val heap = requireNotNull(IsolatedComputeClient.runPython(context, """
            try:
                value = 'x' * 4194304
            except MemoryError:
                print('bounded')
        """.trimIndent()))
        assertTrue(heap.ok)
        assertEquals("bounded", heap.output.trim())
        val output = requireNotNull(IsolatedComputeClient.runPython(context,
            "marker = 123\nprint('X' * 6000)"))
        assertTrue(output.ok)
        assertEquals("X".repeat(4000), output.output)
        assertTrue(output.truncated)
        val failure = requireNotNull(IsolatedComputeClient.runPython(context,
            "print('partial')\nraise ValueError('synthetic')"))
        assertFalse(failure.ok)
        assertEquals("", failure.output)
        assertFalse(failure.truncated)
        val fresh = requireNotNull(IsolatedComputeClient.runPython(context, """
            try:
                marker
            except NameError:
                print(42)
        """.trimIndent()))
        assertTrue(fresh.ok)
        assertEquals("42", fresh.output.trim())
    }

    @Test fun pythonWatchdogTerminatesAndRecovers() {
        val alive = AtomicReference<() -> Boolean>()
        val start = SystemClock.elapsedRealtime()
        val result = IsolatedComputeClient.runPython(context, "while True:\n pass", observe = { alive.set(it) })
        assertNull(result)
        val elapsed = SystemClock.elapsedRealtime() - start
        assertTrue("early failure, not watchdog: $elapsed", elapsed >= 4500)
        assertTrue("host timeout, not watchdog: $elapsed", elapsed < 14000)
        assertFalse("old Binder still alive", requireNotNull(alive.get())())
        val fresh = requireNotNull(IsolatedComputeClient.runPython(context, "print('fresh')"))
        assertTrue(fresh.ok)
        assertEquals("fresh", fresh.output.trim())
    }

    @Test fun pythonRevocationTerminatesAndRecovers() {
        val revoked = AtomicBoolean(false)
        val entered = CountDownLatch(1)
        val alive = AtomicReference<() -> Boolean>()
        val task = FutureTask {
            IsolatedComputeClient.runPython(context, "while True:\n pass", { revoked.get() }) {
                alive.set(it)
                entered.countDown()
            }
        }
        Thread(task).apply { isDaemon = true }.start()
        try {
            assertTrue("no compute transaction", entered.await(5, TimeUnit.SECONDS))
            SystemClock.sleep(300)
            assertFalse(task.isDone)
            val stop = SystemClock.elapsedRealtime()
            revoked.set(true)
            assertNull(task.get(4, TimeUnit.SECONDS))
            assertTrue(SystemClock.elapsedRealtime() - stop < 4000)
            assertFalse("old Binder still alive", requireNotNull(alive.get())())
            val fresh = requireNotNull(IsolatedComputeClient.runPython(context, "print(2+3)"))
            assertTrue(fresh.ok)
            assertEquals("5", fresh.output.trim())
        } finally { revoked.set(true) }
    }
}
