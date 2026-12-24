package app.fds.core

import app.fds.core.execution.InMemoryAuditSink
import app.fds.core.execution.RequestCoordinator
import app.fds.core.policy.PolicyEngine
import app.fds.core.policy.StaticCapabilityChecker
import app.fds.core.tool.*
import app.fds.update.UpgradeGate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CoordinatorAdmissionTest {
    private val entered = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private val runs = AtomicInteger()
    private val tool = object : Tool {
        override val descriptor = ToolDescriptor("test.hold",1,"hold","synthetic",
            buildJsonObject { put("type","object"); put("properties",buildJsonObject {}) },
            RiskLevel.LOW, emptySet(), ApprovalMode.NEVER,1000,false)
        override fun describeAction(arguments: JsonObject) = "test"
        override fun execute(arguments: JsonObject): JsonObject {
            runs.incrementAndGet()
            entered.countDown()
            // Simulate a tool whose underlying work cannot immediately be interrupted.
            while (true) {
                try { check(release.await(10,TimeUnit.SECONDS)); break }
                catch (_: InterruptedException) { }
            }
            return buildJsonObject {}
        }
    }
    private fun coordinator(guard: ((String,JsonObject) -> String?)? = null) =
        RequestCoordinator(ToolRegistry().apply { register(tool) },
            PolicyEngine(StaticCapabilityChecker(emptySet())), InMemoryAuditSink(),guard = guard)
    private fun submit(c: RequestCoordinator) = FutureTask<ToolResult> {
        c.submit(ToolCall("admission-1",tool.descriptor.id,buildJsonObject {}))
    }.also { Thread(it).start() }

    @Test fun t16CancelledFutureStillHoldsAdmissionUntilToolExits() {
        val c = coordinator()
        assertTrue(UpgradeGate.awaitIdle(1000))
        val f = submit(c)
        try {
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            c.cancelAll()
            assertTrue(f.get(5,TimeUnit.SECONDS) is ToolResult.Failure)
            assertEquals(1,UpgradeGate.active())
            assertFalse(UpgradeGate.awaitIdle(0))
            assertEquals(1,runs.get())
        } finally {
            release.countDown()
            assertTrue(UpgradeGate.awaitIdle(5000))
        }
        assertEquals(0,UpgradeGate.active())
    }

    @Test fun t16CancelledDuringPreparationNeverExecutes() {
        val c = coordinator { _,_ ->
            entered.countDown()
            check(release.await(10,TimeUnit.SECONDS))
            null
        }
        val f = submit(c)
        try {
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            c.cancelAll()
        } finally { release.countDown() }
        assertTrue(f.get(5,TimeUnit.SECONDS) is ToolResult.Failure)
        assertEquals(0,runs.get())
        assertEquals(0,UpgradeGate.active())
    }
}
