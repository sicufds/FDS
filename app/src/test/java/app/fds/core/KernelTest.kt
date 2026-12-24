package app.fds.core

import app.fds.core.execution.InMemoryAuditSink
import app.fds.core.execution.RequestCoordinator
import app.fds.core.kernel.FileAuditSink
import app.fds.core.kernel.HardPolicy
import app.fds.core.policy.PolicyEngine
import app.fds.core.policy.StaticCapabilityChecker
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolCall
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolRegistry
import app.fds.core.tool.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.9.125：安全内核——硬禁令、批准后重验、强制备份、停止即撤销。不用任何模型就能跑。 */
class KernelTest {
    private class T(id: String, approval: ApprovalMode = ApprovalMode.NEVER, private val onRun: () -> Unit = {}) : Tool {
        var runs = 0
        override val descriptor = ToolDescriptor(
            id = id, version = 1, name = id, description = "t",
            inputSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject { put("text", buildJsonObject { put("type", "string") }) })
            },
            risk = RiskLevel.LOW, requiredCapabilities = emptySet(), approval = approval, timeoutMs = 1000, readOnly = false
        )
        override fun describeAction(arguments: JsonObject) = "点击「" + (arguments["text"]?.toString() ?: "") + "」"
        override fun execute(arguments: JsonObject): JsonObject { runs++; onRun(); return buildJsonObject { put("ok", true) } }
    }

    private fun coord(
        vararg tools: Tool,
        hard: ((String, JsonObject, Tool) -> String?)? = { id, a, t -> HardPolicy.check(id, a, t.describeAction(a), t.descriptor.readOnly) },
        guard: ((String, JsonObject) -> String?)? = null
    ): RequestCoordinator {
        val r = ToolRegistry(); tools.forEach { r.register(it) }
        return RequestCoordinator(r, PolicyEngine(StaticCapabilityChecker(emptySet())), InMemoryAuditSink(), hard = hard, guard = guard)
    }

    private fun text(t: String) = buildJsonObject { put("text", t) }

    @Test fun moneyIsBlockedOnEveryPath() {
        val tap = T("screen.tap")
        val r = coord(tap).submit(ToolCall("1", "screen.tap", text("确认支付")))
        assertTrue(r is ToolResult.Failure && r.code == ErrorCodes.TARGET_NOT_ALLOWED)
        assertEquals(0, tap.runs)
    }

    @Test fun approvalCannotOverrideHardRule() {
        // 提交时还没问题，等批准期间情况变了（前台换成了银行应用）：批准后重验要拦住
        var front = "com.example.notes"
        val tap = T("screen.tap", ApprovalMode.ALWAYS)
        val c = coord(tap, hard = { id, a, t -> HardPolicy.check(id, a, t.describeAction(a), false, front, { it.contains("bank") }) })
        val first = c.submit(ToolCall("2", "screen.tap", text("下一步")))
        assertTrue(first is ToolResult.PendingApproval)
        front = "com.example.bank"
        val r = c.approve("2")
        assertTrue(r is ToolResult.Failure && r.code == ErrorCodes.TARGET_NOT_ALLOWED)
        assertEquals(0, tap.runs)
    }

    @Test fun backupFailureStopsTheChange() {
        val write = T("file.write")
        val r = coord(write, guard = { _, _ -> "没能备份" }).submit(ToolCall("3", "file.write", text("x")))
        assertTrue(r is ToolResult.Failure && r.code == ErrorCodes.TARGET_NOT_ALLOWED)
        assertEquals(0, write.runs)
    }

    @Test fun guardCrashAlsoStops() {
        val write = T("file.write")
        val r = coord(write, guard = { _, _ -> throw IllegalStateException("disk") }).submit(ToolCall("4", "file.write", text("x")))
        assertTrue(r is ToolResult.Failure && r.code == ErrorCodes.TARGET_NOT_ALLOWED)
        assertEquals(0, write.runs)
    }

    @Test fun stopDuringPreparationMeansNeverStarts() {
        val write = T("file.write")
        lateinit var c: RequestCoordinator
        c = coord(write, guard = { _, _ -> c.cancelAll(); null })  // 备份时用户刚好按了停止
        val r = c.submit(ToolCall("5", "file.write", text("x")))
        assertTrue(r is ToolResult.Failure && r.message.contains("停止"))
        assertEquals(0, write.runs)
    }

    @Test fun stoppedApprovalIsGone() {
        val tap = T("screen.tap", ApprovalMode.ALWAYS)
        val c = coord(tap)
        c.submit(ToolCall("6", "screen.tap", text("下一步")))
        c.cancelAll()
        val r = c.approve("6")
        assertTrue(r !is ToolResult.Success)
        assertEquals(0, tap.runs)
    }

    @Test fun normalToolStillRuns() {
        // 确认测试里的假工具本身是能正常执行的（上面的「拦住」不是因为参数不对）
        val tap = T("screen.tap")
        val c = coord(tap)
        assertTrue(c.submit(ToolCall("7", "screen.tap", text("下一步"))) is ToolResult.PendingApproval)
        assertEquals(0, tap.runs)
        val r = c.approve("7")
        assertTrue(r is ToolResult.Success)
        assertEquals(1, tap.runs)
    }

    @Test fun readingAndCodeAreNotBlockedByWords() {
        // 查资料、写代码时文字里出现「密码」不算动手
        assertNull(HardPolicy.check("file.write", text("密码强度检查程序"), "写文件", false))
        assertNull(HardPolicy.check("screen.read", text(""), "读屏", true))
        assertNotNull(HardPolicy.check("screen.type_text", text("验证码 123456"), "输入文字", false))
    }

    @Test fun backAlwaysAllowedToLeaveProtectedApp() {
        assertNull(HardPolicy.check("screen.back", JsonObject(emptyMap()), "返回", false, "com.bank", { true }))
        assertNotNull(HardPolicy.check("screen.tap", text("确定"), "点", false, "com.bank", { true }))
    }

    @Test fun brokenAuditStopsDangerousTools() {
        assertNotNull(HardPolicy.check("fs.delete", JsonObject(emptyMap()), "删除", false, auditHealthy = false))
        assertNull(HardPolicy.check("fs.delete", JsonObject(emptyMap()), "删除", false, auditHealthy = true))
    }

    @Test fun auditFileHasNoArguments() {
        val dir = java.nio.file.Files.createTempDirectory("audit").toFile()
        val sink = FileAuditSink { dir }
        sink.record(app.fds.core.execution.AuditEvent(1L, "r1", "screen.tap", "success"))
        val text = java.io.File(dir, "audit.log").readText()
        assertEquals("1\tr1\tscreen.tap\tsuccess\n", text)
        assertTrue(sink.healthy)
        val bad = FileAuditSink { null }
        bad.record(app.fds.core.execution.AuditEvent(1L, "r1", "x", "y"))
        assertTrue(!bad.healthy)
    }
}
