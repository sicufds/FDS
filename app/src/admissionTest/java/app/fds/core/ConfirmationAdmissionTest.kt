package app.fds.core

import app.fds.RemoteCaller
import app.fds.Workspaces
import app.fds.core.execution.InMemoryAuditSink
import app.fds.core.execution.RequestCoordinator
import app.fds.core.policy.PolicyEngine
import app.fds.core.policy.StaticCapabilityChecker
import app.fds.core.tool.*
import app.fds.update.UpgradeGate
import app.fds.update.confirmationGate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** Runs in JVM tests and the dedicated security emulator. No platform input. */
class ConfirmationAdmissionTest {
    private val args = buildJsonObject {}
    private val calls = AtomicInteger()
    private val token = java.util.UUID.randomUUID().toString()
    private fun fixture(id: String = "screen.tap", approval: ApprovalMode = ApprovalMode.NEVER,
                        caps: Set<Capability> = emptySet(), prepare: () -> Unit = {},
                        execute: () -> Unit = {}): RequestCoordinator {
        val tool = object : Tool {
            override val descriptor = ToolDescriptor(id, 1, "test", "synthetic",
                buildJsonObject { put("type","object"); put("properties",args) },
                RiskLevel.LOW, caps, approval, 1000, false)
            override fun describeAction(arguments: JsonObject) = "test"
            override fun execute(arguments: JsonObject): JsonObject {
                calls.incrementAndGet()
                execute()
                return args
            }
        }
        return RequestCoordinator(ToolRegistry().apply { register(tool) },
            PolicyEngine(StaticCapabilityChecker(caps)), InMemoryAuditSink(),
            guard = { _, _ -> prepare(); null })
    }
    private fun denied(r: ToolResult) {
        assertTrue(r is ToolResult.Failure)
        assertEquals(ErrorCodes.TARGET_NOT_ALLOWED,(r as ToolResult.Failure).code)
    }
    private fun confirm(block: () -> Unit = {}) {
        assertTrue(confirmationGate.reserve(token))
        try { block() } finally { confirmationGate.release(token) }
    }

    @Test fun activeDeniesOrdinaryScopedAndCapabilityAliases() {
        confirm {
            for ((id,caps) in listOf("screen.tap" to emptySet(), "shizuku.test" to emptySet(),
                "other.control" to setOf(Capability.ACCESSIBILITY_INPUT),
                "other.image" to setOf(Capability.SCREEN_IMAGE))) {
                val c = fixture(id,caps=caps)
                denied(c.submit(ToolCall("plain",id,args)))
                denied(c.submitScoped(id,args) { true })
            }
            assertEquals(0,calls.get())
            assertTrue(fixture("test.local").submit(ToolCall("ok","test.local",args)) is ToolResult.Success)
            assertEquals(1,calls.get())
        }
    }

    @Test fun priorApprovalCannotResumeAfterDismissal() {
        val c = fixture(approval=ApprovalMode.ALWAYS)
        assertTrue(c.submit(ToolCall("old","screen.tap",args)) is ToolResult.PendingApproval)
        val scoped = c.submitScoped("screen.tap",args) { true } as ToolResult.PendingApproval
        confirm()
        denied(c.approve("old"))
        denied(c.approveScoped(scoped.requestId))
        assertEquals(0,calls.get())
        assertTrue(c.submit(ToolCall("new","screen.tap",args)) is ToolResult.PendingApproval)
        assertTrue(c.approve("new") is ToolResult.Success)
        assertEquals(1,calls.get())
    }

    @Test fun workerRejectsConfirmationThatOpenedAndClosedDuringPreparation() {
        val c = fixture(prepare = { confirm() })
        assertTrue(c.submit(ToolCall("queued","screen.tap",args)) is ToolResult.PendingApproval)
        denied(c.approve("queued"))
        assertEquals(0,calls.get())
        confirm()
    }

    @Test fun cancelledFutureDoesNotReleaseRunningScreenTool() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val c = fixture(execute = {
            entered.countDown()
            while (true) {
                try { check(release.await(10,TimeUnit.SECONDS)); break }
                catch (_: InterruptedException) { }
            }
        })
        assertTrue(c.submit(ToolCall("running","screen.tap",args)) is ToolResult.PendingApproval)
        val f = FutureTask { c.approve("running") }
        Thread(f).start()
        try {
            assertTrue(entered.await(5,TimeUnit.SECONDS))
            c.cancelAll()
            assertTrue(f.get(5,TimeUnit.SECONDS) is ToolResult.Failure)
            assertFalse(confirmationGate.reserve(token))
        } finally {
            confirmationGate.release(token)
            release.countDown()
            assertTrue(UpgradeGate.awaitIdle(5000))
        }
        confirm()
    }

    @Test fun exceptionalExitReleasesInput() {
        val c = fixture(execute = { error("simulated failure") })
        assertTrue(c.submit(ToolCall("failure","screen.tap",args)) is ToolResult.PendingApproval)
        assertTrue(c.approve("failure") is ToolResult.Failure)
        assertEquals(1,calls.get())
        confirm()
    }

    @Test fun fileAdmissionTracksRevocationAndDoesNotEscapeWorker() {
        assertFalse(RequestCoordinator.fileCallLive())
        for (id in listOf("fs.edit", "fs.write")) {
            var allowed = true
            val seen = mutableListOf<Boolean>()
            val c = fixture(id, execute = {
                seen.add(RequestCoordinator.fileCallLive())
                allowed = false
                seen.add(RequestCoordinator.fileCallLive())
            })
            denied(c.submitScoped(id, args) { allowed })
            assertEquals(listOf(true, false), seen)
            assertFalse(RequestCoordinator.fileCallLive())
        }
    }

    @Test fun remoteApprovalKeepsSubmitterThroughGuardAndWorker() {
        val seen = java.util.concurrent.CopyOnWriteArrayList<Pair<Boolean, String>>()
        fun record() { seen.add(RemoteCaller.active to Workspaces.currentId()) }
        val c = fixture("test.origin", ApprovalMode.ALWAYS, prepare = ::record, execute = ::record)
        val pending = RemoteCaller.run { c.submit(ToolCall("remote", "test.origin", args)) }
        assertTrue(pending is ToolResult.PendingApproval)
        Workspaces.withAgent("reviewer") {
            assertTrue(c.approve("remote") is ToolResult.Success)
            assertFalse(RemoteCaller.active)
            assertEquals("reviewer", Workspaces.currentId())
        }
        assertEquals(List(2) { true to Workspaces.REMOTE }, seen.toList())
        assertEquals(1, calls.get())
    }

    @Test fun localApprovalPinsWorkspaceAcrossAgentSwitch() {
        val seen = java.util.concurrent.CopyOnWriteArrayList<Pair<Boolean, String>>()
        fun record() { seen.add(RemoteCaller.active to Workspaces.currentId()) }
        val c = fixture("test.origin", ApprovalMode.ALWAYS, prepare = ::record, execute = ::record)
        Workspaces.withAgent("sender") {
            assertTrue(c.submit(ToolCall("local", "test.origin", args)) is ToolResult.PendingApproval)
        }
        Workspaces.withAgent("reviewer") { assertTrue(c.approve("local") is ToolResult.Success) }
        assertEquals(List(2) { false to "sender" }, seen.toList())
    }

    @Test fun nestedOriginRestoredOnExceptionAndImmediateRemoteCannotBorrowLocalWorkspace() {
        val c = fixture("test.origin", execute = {
            check(RemoteCaller.active && Workspaces.currentId() == Workspaces.REMOTE)
        })
        Workspaces.withAgent("local") {
            RemoteCaller.run {
                runCatching { RemoteCaller.run { error("test") } }
                assertTrue(RemoteCaller.active)
                RemoteCaller.carry(false) { assertFalse(RemoteCaller.active) }
                assertTrue(RemoteCaller.active)
                assertTrue(c.submit(ToolCall("immediate", "test.origin", args)) is ToolResult.Success)
                assertEquals("local", Workspaces.currentId())
            }
            assertFalse(RemoteCaller.active)
        }
    }

    @Test fun remoteCannotApproveLocalPendingCall() {
        val c = fixture("test.origin", ApprovalMode.ALWAYS)
        assertTrue(c.submit(ToolCall("mine", "test.origin", args)) is ToolResult.PendingApproval)
        RemoteCaller.run { denied(c.approve("mine")) }
        assertEquals(0, calls.get())
    }

    @Test fun legacyRelayCannotResumeAfterReset() {
        var live = true
        val c = fixture("test.relay", ApprovalMode.ALWAYS)
        val call = ToolCall("legacy-wait", "test.relay", args)
        denied(c.submitLegacyRelay(call) { true })
        assertTrue(RemoteCaller.run { c.submitLegacyRelay(call) { live } } is ToolResult.PendingApproval)
        live = false
        denied(c.approve(call.requestId))
        assertEquals(0, calls.get())
    }

    @Test fun legacyRelayChecksLeaseAgainAtWorkerAdmission() {
        val live = java.util.concurrent.atomic.AtomicBoolean(true)
        val c = fixture("test.relay", prepare = { live.set(false) })
        val call = ToolCall("legacy-queued", "test.relay", args)
        denied(RemoteCaller.run { c.submitLegacyRelay(call) { live.get() } })
        assertEquals(0, calls.get())
    }

    @Test fun legacyRelayStillRunsAsRemoteAfterApproval() {
        val c = fixture("test.relay", ApprovalMode.ALWAYS, execute = { check(RemoteCaller.active) })
        val call = ToolCall("legacy-valid", "test.relay", args)
        assertTrue(RemoteCaller.run { c.submitLegacyRelay(call) { true } } is ToolResult.PendingApproval)
        assertTrue(c.approve(call.requestId) is ToolResult.Success)
        assertEquals(1, calls.get())
    }
}
