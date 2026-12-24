package app.fds.core.kernel.fs

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 撤回最近一次按变更清单执行的文件改动（按账本反向做）。 */
class FsUndoTool(context: Context) : Tool {
    private val ctx = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "files.undo_last", version = 1, name = "撤回刚才的文件整理",
        description = "把最近一次按变更清单改动的手机文件全部撤回（挪走的挪回来、新建的删掉、进回收站的放回去）。",
        inputSchema = buildJsonObject { put("type", "object"); put("properties", buildJsonObject { }) },
        // C07：撤回也是一次改动，要问用户
        risk = RiskLevel.MEDIUM, requiredCapabilities = emptySet(),
        approval = ApprovalMode.ALWAYS, timeoutMs = 120_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String = "撤回最近一次按清单做的文件改动"

    override fun execute(arguments: JsonObject): JsonObject {
        val got: Pair<Int, List<String>>? = try { FsProgram(ctx).undoLast() } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "撤回失败：" + (e.message ?: "").take(80))
        }
        val (n, problems) = got ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有可以撤回的整理（还没执行过，或已经撤回过了）")
        if (n == 0 && problems.isNotEmpty()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, problems.first())
        return buildJsonObject {
            put("undone", n)
            put("problems", buildJsonArray { problems.take(20).forEach { add(it) } })
        }
    }
}
