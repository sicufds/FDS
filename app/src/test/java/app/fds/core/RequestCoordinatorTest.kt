package app.fds.core

import app.fds.core.execution.InMemoryAuditSink
import app.fds.core.execution.RequestCoordinator
import app.fds.core.policy.PolicyEngine
import app.fds.core.policy.StaticCapabilityChecker
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolCall
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.core.tool.ToolRegistry
import app.fds.core.tool.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A tool that counts how many times it really ran. */
private class CountingTool(
    id: String,
    risk: RiskLevel = RiskLevel.LOW,
    approval: ApprovalMode = ApprovalMode.NEVER,
    caps: Set<Capability> = emptySet(),
    allowExtraArgs: Boolean = false,
    private val failWith: String? = null
) : Tool {
    var runs = 0

    override val descriptor = ToolDescriptor(
        id = id,
        version = 1,
        name = id,
        description = "test tool",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("message", buildJsonObject {
                    put("type", "string")
                    put("maxLength", 20)
                })
            })
            put("required", buildJsonArray { add("message") })
            put("additionalProperties", allowExtraArgs)
        },
        risk = risk,
        requiredCapabilities = caps,
        approval = approval,
        timeoutMs = 1000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject) = "do ${descriptor.id}: ${arguments["message"]}"

    override fun execute(arguments: JsonObject): JsonObject {
        runs++
        if (failWith != null) throw IllegalStateException(failWith)
        return buildJsonObject { put("ok", true) }
    }
}

class RequestCoordinatorTest {

    private val audit = InMemoryAuditSink()

    private fun coordinator(
        vararg tools: Tool,
        available: Set<Capability> = emptySet()
    ): RequestCoordinator {
        val registry = ToolRegistry()
        tools.forEach { registry.register(it) }
        return RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(available)), audit)
    }

    private fun args(message: String = "hi") = buildJsonObject { put("message", message) }

    /** 1.9.28：同一个 requestId 同时从很多线程提交，工具只能真的跑一次。 */
    @Test
    fun concurrentSameRequestIdRunsOnce() {
        val ran = java.util.concurrent.atomic.AtomicInteger(0)
        val slow = object : Tool {
            override val descriptor = CountingTool("a.slow").descriptor
            override fun describeAction(arguments: JsonObject) = "slow"
            override fun execute(arguments: JsonObject): JsonObject { ran.incrementAndGet(); Thread.sleep(100); return buildJsonObject { put("ok", true) } }
        }
        val c = coordinator(slow)
        val start = java.util.concurrent.CountDownLatch(1)
        val threads = (0 until 30).map { i ->
            Thread { start.await(); c.submit(ToolCall("same", "a.slow", args("m$i"))) }.also { it.start() }
        }
        start.countDown()
        threads.forEach { it.join() }
        assertEquals(1, ran.get())
        // 跑完以后再交同一个 id，拿到的是第一次的结果，不会再跑
        assertTrue(c.submit(ToolCall("same", "a.slow", args("x"))) is ToolResult.Success)
        assertEquals(1, ran.get())
    }

    /** 1.9.32：同一个 id、不同参数同时交，也只跑一次，且之后拿到的是同一个结果。 */
    @Test
    fun sameIdDifferentArgsRunsOnce() {
        val ran = java.util.concurrent.atomic.AtomicInteger(0)
        val slow = object : Tool {
            override val descriptor = CountingTool("a.slow").descriptor
            override fun describeAction(arguments: JsonObject) = "slow"
            override fun execute(arguments: JsonObject): JsonObject { ran.incrementAndGet(); Thread.sleep(80); return buildJsonObject { put("m", arguments["message"].toString()) } }
        }
        val c = coordinator(slow)
        val start = java.util.concurrent.CountDownLatch(1)
        val ts = listOf("aa", "bb").map { m -> Thread { start.await(); c.submit(ToolCall("dup", "a.slow", args(m))) }.also { it.start() } }
        start.countDown(); ts.forEach { it.join() }
        assertEquals(1, ran.get())
        val r1 = c.submit(ToolCall("dup", "a.slow", args("aa")))
        val r2 = c.submit(ToolCall("dup", "a.slow", args("bb")))
        assertEquals(r1, r2)
    }

    /** 1.9.32：工具正在跑时按停止，很快返回失败，不等工具跑完。 */
    @Test
    fun cancelAllStopsRunningTool() {
        val slow = object : Tool {
            override val descriptor = CountingTool("a.slow").descriptor
            override fun describeAction(arguments: JsonObject) = "slow"
            override fun execute(arguments: JsonObject): JsonObject { Thread.sleep(10_000); return buildJsonObject { put("ok", true) } }
        }
        val c = coordinator(slow)
        var r: ToolResult? = null
        val t0 = System.currentTimeMillis()
        val th = Thread { r = c.submit(ToolCall("long", "a.slow", args())) }.also { it.start() }
        Thread.sleep(150)
        c.cancelAll()
        th.join(3000)
        assertTrue(r is ToolResult.Failure)
        assertTrue(System.currentTimeMillis() - t0 < 3000)
    }

    /** 1.9.32：等审批超过 50 个后被挤掉的，不能再假装还能批，批了也不会跑。 */
    @Test
    fun evictedApprovalIsNotPending() {
        val tool = CountingTool("a.ask", approval = ApprovalMode.ALWAYS)
        val c = coordinator(tool)
        for (i in 0 until 60) c.submit(ToolCall("p$i", "a.ask", args()))
        val again = c.submit(ToolCall("p0", "a.ask", args()))
        assertFalse(again is ToolResult.PendingApproval)
        assertFalse(c.approve("p0") is ToolResult.Success)
        assertEquals(0, tool.runs)
        // 最近的还能正常批
        assertTrue(c.approve("p59") is ToolResult.Success)
        assertEquals(1, tool.runs)
    }

    /** 1.9.32：结果缓存（500 条）淘汰以后，旧 id 再交也不会重新执行。 */
    @Test
    fun evictedResultDoesNotRerun() {
        val tool = CountingTool("a.one")
        val c = coordinator(tool)
        for (i in 0 until 600) c.submit(ToolCall("r$i", "a.one", args()))
        assertEquals(600, tool.runs)
        c.submit(ToolCall("r0", "a.one", args()))
        assertEquals(600, tool.runs)
    }

    @Test
    fun catalogReturnsDescriptors() {
        val registry = ToolRegistry()
        registry.register(CountingTool("a.one"))
        registry.register(CountingTool("a.two"))
        assertEquals(listOf("a.one", "a.two"), registry.descriptors().map { it.id })
    }

    @Test
    fun unknownToolIsRejected() {
        val c = coordinator(CountingTool("a.one"))
        val r = c.submit(ToolCall("r1", "no.such.tool", args()))
        assertTrue(r is ToolResult.Failure)
        assertEquals(ErrorCodes.UNKNOWN_TOOL, (r as ToolResult.Failure).code)
    }

    @Test
    fun malformedArgumentsAreRejectedAndNothingRuns() {
        val tool = CountingTool("a.one")
        val c = coordinator(tool)
        val bad = listOf(
            buildJsonObject { },
            buildJsonObject { put("message", 5) },
            buildJsonObject { put("message", "x".repeat(21)) },
            buildJsonObject { put("message", "hi"); put("extra", "no") }
        )
        bad.forEachIndexed { i, a ->
            val r = c.submit(ToolCall("bad$i", "a.one", a))
            assertTrue("case $i", r is ToolResult.Failure)
            assertEquals(ErrorCodes.INVALID_ARGUMENTS, (r as ToolResult.Failure).code)
        }
        assertEquals(0, tool.runs)
    }

    @Test
    fun oversizedArgumentsAreRejected() {
        val tool = CountingTool("a.one", allowExtraArgs = true)
        val c = coordinator(tool)
        val huge = buildJsonObject { put("message", "hi"); put("blob", "x".repeat(70000)) }
        val r = c.submit(ToolCall("big", "a.one", huge))
        assertEquals(ErrorCodes.INVALID_ARGUMENTS, (r as ToolResult.Failure).code)
        assertEquals(0, tool.runs)
    }

    @Test
    fun invalidIdsAreRejected() {
        val c = coordinator(CountingTool("a.one"))
        val r = c.submit(ToolCall("", "a.one", args()))
        assertEquals(ErrorCodes.INVALID_REQUEST, (r as ToolResult.Failure).code)
    }

    @Test
    fun lowRiskToolRunsAndReturnsStructuredResult() {
        val tool = CountingTool("a.one")
        val c = coordinator(tool)
        val r = c.submit(ToolCall("r1", "a.one", args()))
        assertTrue(r is ToolResult.Success)
        assertEquals(1, tool.runs)
    }

    @Test
    fun approvalRequiredCallDoesNotRunUntilApproved() {
        val tool = CountingTool("a.ask", approval = ApprovalMode.ALWAYS)
        val c = coordinator(tool)
        val first = c.submit(ToolCall("r1", "a.ask", args()))
        assertTrue(first is ToolResult.PendingApproval)
        assertEquals(0, tool.runs)

        // Resubmitting the same request id must not run it either.
        val again = c.submit(ToolCall("r1", "a.ask", args()))
        assertTrue(again is ToolResult.PendingApproval)
        assertEquals(0, tool.runs)

        val approved = c.approve("r1")
        assertTrue(approved is ToolResult.Success)
        assertEquals(1, tool.runs)

        // Approving twice never runs it twice.
        c.approve("r1")
        c.submit(ToolCall("r1", "a.ask", args()))
        assertEquals(1, tool.runs)
    }

    @Test
    fun deniedCallNeverRuns() {
        val tool = CountingTool("a.ask", approval = ApprovalMode.ALWAYS)
        val c = coordinator(tool)
        c.submit(ToolCall("r1", "a.ask", args()))
        val denied = c.deny("r1")
        assertTrue(denied is ToolResult.Denied)
        // A late approve cannot revive a denied request.
        val late = c.approve("r1")
        assertTrue(late is ToolResult.Denied)
        assertEquals(0, tool.runs)
    }

    @Test
    fun approvingARequestThatWasNeverSubmittedDoesNothing() {
        val tool = CountingTool("a.ask", approval = ApprovalMode.ALWAYS)
        val c = coordinator(tool)
        val r = c.approve("forged")
        assertTrue(r is ToolResult.Failure)
        assertEquals(0, tool.runs)
    }

    @Test
    fun highRiskToolAlwaysNeedsApprovalEvenIfDescriptorSaysNever() {
        val tool = CountingTool("a.risky", risk = RiskLevel.HIGH, approval = ApprovalMode.NEVER)
        val c = coordinator(tool)
        val r = c.submit(ToolCall("r1", "a.risky", args()))
        assertTrue(r is ToolResult.PendingApproval)
        assertEquals(0, tool.runs)
    }

    @Test
    fun callerCannotOverrideRiskOrApprovalViaArguments() {
        // Strict schema: extra fields are rejected.
        val strict = CountingTool("a.strict", approval = ApprovalMode.ALWAYS)
        // Permissive schema: extra fields are accepted, but must still change nothing.
        val loose = CountingTool("a.loose", approval = ApprovalMode.ALWAYS, allowExtraArgs = true)
        val c = coordinator(strict, loose)
        val sneaky = buildJsonObject {
            put("message", "hi")
            put("approved", true)
            put("risk", "LOW")
            put("approval", "NEVER")
        }
        val r1 = c.submit(ToolCall("s1", "a.strict", sneaky))
        assertEquals(ErrorCodes.INVALID_ARGUMENTS, (r1 as ToolResult.Failure).code)
        val r2 = c.submit(ToolCall("s2", "a.loose", sneaky))
        assertTrue(r2 is ToolResult.PendingApproval)
        assertEquals(0, strict.runs)
        assertEquals(0, loose.runs)
    }

    @Test
    fun resubmittingARequestIdCannotChangeAPendingCall() {
        val tool = CountingTool("a.ask", approval = ApprovalMode.ALWAYS)
        val c = coordinator(tool)
        c.submit(ToolCall("r1", "a.ask", args("original")))
        val swapped = c.submit(ToolCall("r1", "a.ask", args("swapped")))
        assertTrue(swapped is ToolResult.PendingApproval)
        val summary = (swapped as ToolResult.PendingApproval).summary
        assertTrue(summary.contains("original"))
        assertFalse(summary.contains("swapped"))
        c.approve("r1")
        assertEquals(1, tool.runs)
    }

    @Test
    fun sameRequestIdNeverRunsTwice() {
        val tool = CountingTool("a.one")
        val c = coordinator(tool)
        c.submit(ToolCall("r1", "a.one", args()))
        c.submit(ToolCall("r1", "a.one", args()))
        assertEquals(1, tool.runs)
    }

    @Test
    fun missingCapabilityBlocksExecution() {
        val tool = CountingTool("a.acc", caps = setOf(Capability.ACCESSIBILITY_SERVICE))
        val c = coordinator(tool)
        val r = c.submit(ToolCall("r1", "a.acc", args()))
        assertEquals(ErrorCodes.CAPABILITY_UNAVAILABLE, (r as ToolResult.Failure).code)
        assertEquals(0, tool.runs)

        val tool2 = CountingTool("a.acc", caps = setOf(Capability.ACCESSIBILITY_SERVICE))
        val c2 = coordinator(tool2, available = setOf(Capability.ACCESSIBILITY_SERVICE))
        assertTrue(c2.submit(ToolCall("r1", "a.acc", args())) is ToolResult.Success)
    }

    @Test
    fun toolFailureDoesNotLeakDetails() {
        val tool = CountingTool("a.boom", failWith = "secret-detail-xyz")
        val c = coordinator(tool)
        val r = c.submit(ToolCall("r1", "a.boom", args()))
        assertEquals(ErrorCodes.EXECUTION_FAILED, (r as ToolResult.Failure).code)
        assertFalse(r.message.contains("secret-detail-xyz"))
    }

    @Test
    fun toolCanReportAStableErrorCode() {
        val tool = object : Tool {
            override val descriptor = CountingTool("a.code").descriptor
            override fun describeAction(arguments: JsonObject) = "x"
            override fun execute(arguments: JsonObject): JsonObject =
                throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "app is not installed")
        }
        val c = coordinator(tool)
        val r = c.submit(ToolCall("r1", "a.code", args()))
        assertEquals(ErrorCodes.TARGET_NOT_FOUND, (r as ToolResult.Failure).code)
    }

    @Test
    fun auditLogDoesNotContainArguments() {
        val c = coordinator(CountingTool("a.one"))
        c.submit(ToolCall("r1", "a.one", args("SECRET-PAYLOAD")))
        val events = audit.events()
        assertEquals(1, events.size)
        assertEquals("success", events[0].outcome)
        assertFalse(events.toString().contains("SECRET-PAYLOAD"))
    }
}

/** Experimental proof path must never be readable/approvable through legacy request IDs. */
class ScopedRequestCoordinatorTest {
    private fun args() = buildJsonObject { put("message", "hi") }
    private fun coordinator(tool: Tool, guard: ((String, JsonObject) -> String?)? = null): RequestCoordinator {
        val registry = ToolRegistry().apply { register(tool) }
        return RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), InMemoryAuditSink(), guard = guard)
    }

    @Test fun reservedIdsCannotBeSubmittedOrReadByLegacyCallers() {
        val t = CountingTool("a.read")
        val c = coordinator(t)
        val a = c.submitScoped("a.read", args()) { true }
        val b = c.submitScoped("a.read", args()) { true }
        assertTrue(a is ToolResult.Success)
        assertTrue(b is ToolResult.Success)
        assertFalse(a.requestId == b.requestId)
        assertTrue(c.submit(ToolCall(a.requestId, "a.read", args())) is ToolResult.Failure)
        assertTrue(c.approve(a.requestId) is ToolResult.Failure)
        assertTrue(c.deny(a.requestId) is ToolResult.Failure)
        assertEquals(2, t.runs)
    }

    @Test fun localApprovalCannotBeReplacedByLegacyApprovalAndRevocationWins() {
        val t = CountingTool("a.write", approval = ApprovalMode.ALWAYS)
        val c = coordinator(t)
        var live = true
        val pending = c.submitScoped("a.write", args()) { live }
        assertTrue(pending is ToolResult.PendingApproval)
        assertTrue(c.approve(pending.requestId) is ToolResult.Failure)
        assertEquals(0, t.runs)
        live = false
        assertTrue(c.approveScoped(pending.requestId) is ToolResult.Failure)
        assertEquals(0, t.runs)
    }

    @Test fun revocationDuringPreparationStopsWorker() {
        val t = CountingTool("a.read")
        val live = java.util.concurrent.atomic.AtomicBoolean(true)
        val c = coordinator(t) { _, _ -> live.set(false); null }
        val result = c.submitScoped("a.read", args()) { live.get() }
        assertTrue(result is ToolResult.Failure)
        assertEquals(0, t.runs)
    }

    @Test fun missingOrThrowingAuthorizationFailsClosed() {
        val t = CountingTool("a.read")
        val c = coordinator(t)
        assertTrue(c.submitScoped("a.read", args()) { false } is ToolResult.Failure)
        assertTrue(c.submitScoped("a.read", args()) { error("authorization unavailable") } is ToolResult.Failure)
        assertEquals(0, t.runs)
    }

    @Test fun stopInvalidatesPendingScopedRequest() {
        val t = CountingTool("a.write", approval = ApprovalMode.ALWAYS)
        val c = coordinator(t)
        val pending = c.submitScoped("a.write", args()) { true }
        assertTrue(pending is ToolResult.PendingApproval)
        c.cancelAll()
        assertTrue(c.approveScoped(pending.requestId) is ToolResult.Failure)
        assertEquals(0, t.runs)
    }

    /** 停一个插件，别的插件和智能体正在做的不受影响；停智能体也不影响插件。 */
    @Test
    fun stoppingOnePluginLeavesTheRestRunning() {
        val slow = object : Tool {
            override val descriptor = ToolDescriptor("test.slow", 1, "慢", "test tool", buildJsonObject { put("type", "object") }, RiskLevel.LOW, emptySet(), ApprovalMode.NEVER, 20_000, false)
            override fun describeAction(arguments: JsonObject) = "慢"
            override fun execute(arguments: JsonObject): JsonObject { Thread.sleep(8_000); return JsonObject(emptyMap()) }
        }
        val c = RequestCoordinator(ToolRegistry().apply { register(slow) }, PolicyEngine(StaticCapabilityChecker(emptySet())), InMemoryAuditSink())
        val ended = java.util.concurrent.ConcurrentHashMap<String, Long>(); val from = System.currentTimeMillis()
        val l = listOf("plugin:a", "plugin:b", "someone").map { who -> Thread { app.fds.Workspaces.withAgent(who) { c.submit(ToolCall("r-$who", "test.slow", JsonObject(emptyMap()))) }; ended[who] = System.currentTimeMillis() - from }.apply { start() } }
        Thread.sleep(1_000); RequestCoordinator.cancelRole("plugin:a"); Thread.sleep(700); assertEquals(setOf("plugin:a"), ended.keys.toSet())
        c.cancelAll(); Thread.sleep(700); assertEquals(setOf("plugin:a", "someone"), ended.keys.toSet())
        l.forEach { it.join() }; assertTrue("$ended", ended.getValue("plugin:b") >= 7_900)
    }
}
