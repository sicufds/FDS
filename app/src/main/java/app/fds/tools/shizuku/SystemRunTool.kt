package app.fds.tools.shizuku

import android.content.Context
import app.fds.core.command.SystemCommand
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.screen.ScreenPrivacy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 系统命令执行器。只执行 [SystemCommand] 认得的命令，没有自由 shell。
 * 查看和改动分成两个工具：查看的不弹窗打扰，改动的每次都问，并记下怎么还原。
 */
class SystemRunTool(private val context: Context, private val changes: Boolean) : Tool {
    override val descriptor = ToolDescriptor(
        id = if (changes) "system.run" else "system.look", version = 1, name = if (changes) "执行系统命令" else "查看系统信息",
        description = (if (changes) "用高级权限执行一条会改动手机的系统命令，除专用设备（DPM 级）外每次都会先问用户；能还原的会记下来，用户可在「高级权限」页一键还原。" else "用高级权限执行一条只查看、不改动的系统命令。") +
            "只认这些写法（<app> 写包名）：" + SystemCommand.brief(!changes),
        inputSchema = buildJsonObject {
            put("type", "object"); put("properties", buildJsonObject { put("command", buildJsonObject { put("type", "string"); put("maxLength", 300) }) })
            put("required", buildJsonArray { add("command") }); put("additionalProperties", false)
        },
        risk = if (changes) RiskLevel.HIGH else RiskLevel.LOW, requiredCapabilities = setOf(Capability.SHIZUKU),
        approval = if (changes) ApprovalMode.ALWAYS else ApprovalMode.NEVER, timeoutMs = 40_000, readOnly = !changes
    )
    private fun raw(a: JsonObject) = (a["command"] as? JsonPrimitive)?.contentOrNull.orEmpty()

    override fun describeAction(arguments: JsonObject): String = try { SystemCommand.parse(raw(arguments)).let { o ->
        o.what + (o.app?.let { "：" + label(it) } ?: "") + "\n命令：" + o.text + if (o.canUndo) "\n可以在「高级权限」页还原" else "" }
    } catch (_: SystemCommand.No) { "系统命令：" + raw(arguments).take(100) }
    private fun label(pkg: String) = try { context.packageManager.run { getApplicationLabel(getApplicationInfo(pkg, 0)).toString() } + "（$pkg）" } catch (_: Exception) { pkg }

    override fun execute(arguments: JsonObject): JsonObject {
        val op = try { SystemCommand.parse(raw(arguments)) } catch (e: SystemCommand.No) { throw ToolException(ErrorCodes.INVALID_ARGUMENTS, e.message!!) }
        if (op.reads == changes) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, if (changes) "这条只查看，用 system.look" else "这条会改动手机，用 system.run")
        problem(op)?.let { throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "不能执行：$it") }
        val undo = if (op.reads) null else op.undo(op.before?.let(::run).orEmpty())
        // 先记下怎么还原再动手
        if (undo != null) RootUndo.addCommand(context, op.what + (op.app?.let { " $it" } ?: ""), undo)
        val out = run(op.text)
        if (op.text.startsWith("pm enable ")) RootUndo.removeCommand(context, op.text)
        return buildJsonObject { put("text", out.trim().take(if (op.reads) 6000 else 500).ifEmpty { "已执行：" + op.text }); if (undo != null) put("undo", "用户可在「高级权限」页还原") }
    }

    /** 对象能不能动。执行前再查一次，不看 Core 当时怎么说。 */
    private fun problem(op: SystemCommand.Op): String? {
        val pkg = op.app
        if (pkg != null) {
            if (pkg.startsWith("app.fds")) return "不能对 FDS 自己执行系统命令"
            if (ScreenPrivacy.isProtected(pkg)) return "这是支付、银行这类受保护的应用"
            if (!op.reads) RootGuard.packageProblem(context, pkg)?.let { return it }
        }
        val w = op.text.split(' ')
        if (w[0] == "settings") RootGuard.settingProblem(w[2], w[3], w.getOrElse(4) { "0" })?.let { return it }
        return null
    }

    private fun run(command: String): String {
        val (code, text) = try { ShizukuShell.run(command) } catch (e: Throwable) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "高级权限没能执行：" + (e.message ?: e.javaClass.simpleName).take(150)) }
        if (code != 0) throw ToolException(ErrorCodes.EXECUTION_FAILED, "系统没有执行成功：" + text.trim().take(300)); return text
    }
}
