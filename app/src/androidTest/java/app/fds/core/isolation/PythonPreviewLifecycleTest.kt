package app.fds.core.isolation

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.core.kernel.fs.PhoneLib
import app.fds.core.kernel.grant.Grants
import app.fds.core.kernel.grant.Scope
import app.fds.core.kernel.grant.TaskHandle
import app.fds.workerprotocol.WorkerIdentity
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Synthetic jobs only: no files, sensitive data or real device actions. */
@RunWith(AndroidJUnit4::class)
class PythonPreviewLifecycleTest {
    @org.junit.Before fun enableFixtureConsent() {
        val store = Grants.store
        store.revokePreview()
        check(store.allowPreview(store.previewConsent()))
    }
    @org.junit.After fun clearFixtureConsent() { Grants.store.revokePreview() }

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun lease(): TaskHandle = requireNotNull(Grants.beginTask {
        Scope.of("script.preview:python-worker") })

    private fun busy(h: TaskHandle, entered: CountDownLatch): FutureTask<JSONObject> {
        val task = FutureTask {
            SeparatePythonFilePreview.run(context, h, """
                import fds
                fds.say("entered")
                while True:
                    pass
            """.trimIndent(), PhoneLib.INIT, PhoneLib.PY, { tool, _ ->
                check(tool == "__say")
                entered.countDown()
                """{"ok":true,"data":{}}"""
            }, { false })
        }
        Thread(task, "preview-lifecycle-test").apply { isDaemon = true }.start()
        return task
    }

    private fun assertFreshWorkerWorks() {
        val h = lease()
        try {
            val result = SeparatePythonFilePreview.run(context, h,
                """import fds
fds.call("__fs_manifest", ops=[])
print("fresh worker")
""", PhoneLib.INIT, PhoneLib.PY,
                { tool, _ ->
                    check(tool == "__fs_manifest")
                    """{"ok":true,"data":{}}"""
                }, { false })
            assertTrue(result.toString(), result.optBoolean("ok"))
        } finally { Grants.endTask(h) }
    }

    @Test fun stoppingLeaseTerminatesBusyInterpreterAndAllowsFreshWorker() {
        assertEquals(WorkerIdentity.HOST_TEST, context.packageName)
        val h = lease()
        val entered = CountDownLatch(1)
        val task = busy(h, entered)
        try {
            assertTrue("Python loop never entered", entered.await(10, TimeUnit.SECONDS))
            SystemClock.sleep(250)
            assertFalse("job exited before cancellation", task.isDone)
            Grants.endTask(h)
            val result = task.get(8, TimeUnit.SECONDS)
            assertFalse(result.toString(), result.optBoolean("ok"))
        } finally { Grants.endTask(h) }
        assertFreshWorkerWorks()
    }

    @Test fun independentWatchdogTerminatesBusyInterpreterBeforeHostDeadline() {
        assertEquals(WorkerIdentity.HOST_TEST, context.packageName)
        val h = lease()
        val entered = CountDownLatch(1)
        val start = SystemClock.elapsedRealtime()
        val task = busy(h, entered)
        try {
            assertTrue("Python loop never entered", entered.await(10, TimeUnit.SECONDS))
            val result = task.get(27, TimeUnit.SECONDS)
            assertFalse(result.toString(), result.optBoolean("ok"))
            assertTrue("host timeout, not worker watchdog",
                SystemClock.elapsedRealtime() - start < 29_000)
        } finally { Grants.endTask(h) }
        assertFreshWorkerWorks()
    }

    @Test fun computeHasNoPreviewGrantOrDeviceBrokerAndStartsFresh() {
        assertEquals(WorkerIdentity.HOST_TEST, context.packageName)
        Grants.store.revokePreview()
        val first = SeparatePythonFilePreview.runComputeTest(context, """
            import json, statistics, os
            try:
                import fds
                raise AssertionError("device bridge installed")
            except ModuleNotFoundError:
                pass
            assert not os.path.exists("phone")
            with open("marker.txt", "w") as f:
                f.write("synthetic")
            print(json.dumps({"mean": statistics.mean([2, 4, 6]), "sum": sum(range(10))}))
        """.trimIndent(), { false })
        assertTrue(first.toString(), first.optBoolean("ok"))
        val values = JSONObject(first.getString("output").trim())
        assertEquals(4, values.getInt("mean"))
        assertEquals(45, values.getInt("sum"))

        val second = SeparatePythonFilePreview.runComputeTest(context, """
            import os
            assert not os.path.exists("marker.txt")
            print("fresh compute")
        """.trimIndent(), { false })
        assertTrue(second.toString(), second.optBoolean("ok"))
        assertEquals("fresh compute", second.getString("output").trim())
    }

    @Test fun cancelledComputeCannotReturnAResult() {
        assertEquals(WorkerIdentity.HOST_TEST, context.packageName)
        val stopped = SeparatePythonFilePreview.runComputeTest(context, "print('not admitted')", { true })
        assertFalse(stopped.toString(), stopped.optBoolean("ok"))
        assertFalse(stopped.optString("output").contains("not admitted"))
        val next = SeparatePythonFilePreview.runComputeTest(context, "print(6 * 7)", { false })
        assertTrue(next.toString(), next.optBoolean("ok"))
        assertEquals("42", next.getString("output").trim())
    }

    @Test fun revokingActiveComputeKillsExactWorkerAndAllowsFreshCompute() {
        assertEquals(WorkerIdentity.HOST_TEST, context.packageName)
        Grants.store.revokePreview()
        val revoked = java.util.concurrent.atomic.AtomicBoolean(false)
        val entered = CountDownLatch(1)
        val alive = java.util.concurrent.atomic.AtomicReference<() -> Boolean>()
        val task = FutureTask {
            SeparatePythonFilePreview.runComputeObserved(context, """
                import time
                time.sleep(18)
                print("late private output")
            """.trimIndent(), { revoked.get() }) { probe ->
                alive.set(probe)
                entered.countDown()
            }
        }
        Thread(task, "compute-revocation-test").apply { isDaemon = true }.start()
        try {
            assertTrue("compute IPC not reached", entered.await(10, TimeUnit.SECONDS))
            SystemClock.sleep(1200)
            assertFalse("compute completed before revoke", task.isDone)
            assertTrue("worker not alive before revoke", requireNotNull(alive.get())())
            val start = SystemClock.elapsedRealtime()
            revoked.set(true)
            val stopped = task.get(8, TimeUnit.SECONDS)
            assertFalse(stopped.toString(), stopped.optBoolean("ok"))
            assertFalse(stopped.toString().contains("late private output"))
            assertFalse("exact Worker Binder still alive", requireNotNull(alive.get())())
            assertTrue("revocation must not wait for watchdog", SystemClock.elapsedRealtime() - start < 8000)
            val next = SeparatePythonFilePreview.runComputeTest(context, "print('fresh after revoke')", { false })
            assertTrue(next.toString(), next.optBoolean("ok"))
            assertEquals("fresh after revoke", next.getString("output").trim())
        } finally { revoked.set(true) }
    }

    @Test fun computeWatchdogKillsSleepingWorkerBeforeHostTimeout() {
        assertEquals(WorkerIdentity.HOST_TEST, context.packageName)
        val alive = java.util.concurrent.atomic.AtomicReference<() -> Boolean>()
        val start = SystemClock.elapsedRealtime()
        val stopped = SeparatePythonFilePreview.runComputeObserved(context, """
            import time
            time.sleep(45)
            print("late watchdog output")
        """.trimIndent(), { false }) { probe -> alive.set(probe) }
        assertFalse(stopped.toString(), stopped.optBoolean("ok"))
        assertFalse(stopped.toString().contains("late watchdog output"))
        assertFalse("exact Worker Binder still alive", requireNotNull(alive.get())())
        val elapsed = SystemClock.elapsedRealtime() - start
        assertTrue("early failure, not watchdog: $elapsed", elapsed >= 18_000)
        assertTrue("host timeout, not watchdog: $elapsed", elapsed < 29_000)
        val next = SeparatePythonFilePreview.runComputeTest(context, "print(42)", { false })
        assertTrue(next.toString(), next.optBoolean("ok"))
        assertEquals("42", next.getString("output").trim())
    }

    @Test fun computeHasHardProcessLimitsAndCannotWriteOversizedFile() {
        assertEquals(WorkerIdentity.HOST_TEST, context.packageName)
        val result = SeparatePythonFilePreview.runComputeTest(context, """
            import os, resource
            cpu = resource.getrlimit(resource.RLIMIT_CPU)
            size = resource.getrlimit(resource.RLIMIT_FSIZE)
            assert 0 < cpu[0] == cpu[1] <= 15
            assert 0 < size[0] == size[1] <= 2 * 1024 * 1024
            assert resource.getrlimit(resource.RLIMIT_CORE) == (0, 0)
            address_space = resource.getrlimit(resource.RLIMIT_AS)
            assert 0 < address_space[0] == address_space[1] != resource.RLIM_INFINITY
            import mmap
            try:
                mapping = mmap.mmap(-1, 512 * 1024 * 1024)
                mapping.close()
                raise AssertionError("address-space budget exceeded")
            except (OSError, MemoryError):
                pass
            try:
                resource.setrlimit(resource.RLIMIT_FSIZE, (size[0] + 1, size[1] + 1))
                raise AssertionError("hard limit raised")
            except (OSError, ValueError):
                pass
            with open("bounded.bin", "wb", buffering=0) as f:
                try:
                    written = f.write(b"x" * (size[0] + 1))
                    assert written <= size[0]
                except OSError:
                    pass
            assert os.path.getsize("bounded.bin") <= size[0]
            print("limits verified")
        """.trimIndent(), { false })
        assertTrue(result.toString(), result.optBoolean("ok"))
        assertEquals("limits verified", result.getString("output").trim())
    }

    @Test fun computeBoundsCombinedOutputAndReportsTruncation() {
        assertEquals(WorkerIdentity.HOST_TEST, context.packageName)
        val result = SeparatePythonFilePreview.runComputeTest(context, """
            import sys, io
            print("A" * 3000, end="")
            try:
                sys.stdout.seek(10000000)
                raise AssertionError("seek permitted")
            except io.UnsupportedOperation:
                pass
            print("B" * 2000, file=sys.stderr, end="")
            print("C" * 10000, end="")
        """.trimIndent(), { false })
        assertTrue(result.toString(), result.optBoolean("ok"))
        assertEquals("A".repeat(3000) + "B".repeat(1000), result.getString("output"))
        assertTrue(result.optBoolean("truncated"))
        val clean = SeparatePythonFilePreview.runComputeTest(context, "print('fresh')", { false })
        assertTrue(clean.toString(), clean.optBoolean("ok"))
        assertFalse(clean.optBoolean("truncated"))
    }

    @Test fun computeDoesNotFormatUserException() {
        val result = SeparatePythonFilePreview.runComputeTest(context, """
            class TestError(Exception):
                def __str__(self):
                    print("called custom formatter")
                    return "secret diagnostic"
            raise TestError()
        """.trimIndent(), { false })
        assertFalse(result.toString(), result.optBoolean("ok"))
        assertFalse(result.toString().contains("called custom formatter"))
        assertFalse(result.toString().contains("secret diagnostic"))
    }

    @Test fun computeCannotEnumerateParentOrCreateWorkspaceAlias() {
        assertEquals(WorkerIdentity.HOST_TEST, context.packageName)
        val result = SeparatePythonFilePreview.runComputeTest(context, """
            import os
            for operation in (lambda: os.listdir(".."),
                              lambda: os.scandir(".."),
                              lambda: os.symlink("../other", "alias")):
                try:
                    operation()
                    raise AssertionError("unexpected workspace access")
                except PermissionError:
                    pass
            print("workspace guard verified")
        """.trimIndent(), { false })
        assertTrue(result.toString(), result.optBoolean("ok"))
        assertEquals("workspace guard verified", result.getString("output").trim())
    }

    @Test fun computeToolRunsThroughLocalCoordinatorWithoutPreviewConsentOrDeviceGrant() {
        assertTrue(ComputePythonTool.enabled(context))
        Grants.store.revokePreview()
        val tool = ComputePythonTool(context)
        val registry = app.fds.core.tool.ToolRegistry().apply { register(tool) }
        val coordinator = app.fds.core.execution.RequestCoordinator(registry,
            app.fds.core.policy.PolicyEngine(app.fds.core.policy.StaticCapabilityChecker(emptySet())),
            app.fds.core.execution.InMemoryAuditSink())
        val pin = app.fds.Principals.LocalPin(app.fds.Characters.DEFAULT_ID, app.fds.Principals.Policy(
            mode = app.fds.Principals.Mode.DENY, apps = setOf("test.social"))) { true }
        val args = kotlinx.serialization.json.buildJsonObject {
            put("code", kotlinx.serialization.json.JsonPrimitive(if (app.fds.BuildConfig.FDS_EMBEDDED_PYTHON)
                "print(20)" else """
                import statistics
                try:
                    import fds
                    raise AssertionError("unexpected device callback")
                except ModuleNotFoundError:
                    pass
                print(statistics.mean([10, 20, 30]))
            """.trimIndent()))
        }
        assertTrue(runCatching { tool.execute(args) }.isFailure)
        app.fds.Workspaces.withAgent(app.fds.Workspaces.MAIN) {
            val denied = coordinator.submit(app.fds.core.tool.ToolCall("no-role", "compute.python", args))
            assertTrue(denied is app.fds.core.tool.ToolResult.Failure)
            val result = coordinator.submit(app.fds.core.tool.ToolCall("local-compute", "compute.python", args), pin)
            assertTrue(result.toString(), result is app.fds.core.tool.ToolResult.Success)
            val data = (result as app.fds.core.tool.ToolResult.Success).data
            assertEquals("20", (data["output"] as kotlinx.serialization.json.JsonPrimitive).content.trim())
            assertEquals(if (app.fds.BuildConfig.FDS_EMBEDDED_PYTHON) "embedded_isolated_uid_compute_test" else "separate_uid_compute_test",
                (data["environment"] as kotlinx.serialization.json.JsonPrimitive).content)
        }
    }

    @Test fun productionProfileNeverAcceptsDisposableTestPair() {
        assertEquals(WorkerIdentity.HOST_TEST, context.packageName)
        assertNotNull(WorkerIdentity.workerUid(context, false, ""))
        assertNull(WorkerIdentity.workerUid(context, false, "a".repeat(64)))
        assertNull(WorkerIdentity.workerUid(context, true, "a".repeat(64)))
        assertNull(WorkerIdentity.workerUid(context, true, ""))
    }
}
