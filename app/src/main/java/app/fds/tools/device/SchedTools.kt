package app.fds.tools.device

import android.content.Context
import app.fds.Sched
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

private fun sch(props: JsonObject, required: List<String> = emptyList()): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", props)
    if (required.isNotEmpty()) put("required", buildJsonArray { for (r in required) add(r) })
    put("additionalProperties", false)
}

private fun sd(id: String, name: String, description: String, schema: JsonObject, approval: ApprovalMode, readOnly: Boolean) =
    ToolDescriptor(
        id = id, version = 1, name = name, description = description, inputSchema = schema,
        risk = RiskLevel.LOW, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = approval, timeoutMs = 10_000, readOnly = readOnly
    )

private fun a(o: JsonObject, k: String): String? = (o[k] as? JsonPrimitive)?.contentOrNull

/** schedule.add：建一个定时任务（到点后台只读执行，用通知告诉用户结果）。 */
class SchedAddTool(context: Context) : Tool {
    private val app = context.applicationContext
    override val descriptor = sd(
        "schedule.add", "添加定时任务",
        "添加定时任务：每天或一次，到点 FDS 在后台做 text 中的事（只能读取信息、计算、汇总，不能操作手机），结果用通知告诉用户。hour 0-23，minute 0-59，daily 为 true 表示每天。",
        sch(buildJsonObject {
            put("hour", buildJsonObject { put("type", "integer") })
            put("minute", buildJsonObject { put("type", "integer") })
            put("daily", buildJsonObject { put("type", "boolean") })
            put("text", buildJsonObject { put("type", "string"); put("maxLength", 200) })
        }, listOf("hour", "minute", "text")),
        ApprovalMode.ALWAYS, false
    )

    override fun describeAction(arguments: JsonObject): String =
        "添加定时任务：" + (a(arguments, "hour") ?: "?") + ":" + (a(arguments, "minute") ?: "?").padStart(2, '0') + " " + (a(arguments, "text") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val h = a(arguments, "hour")?.toIntOrNull() ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少 hour")
        val m = a(arguments, "minute")?.toIntOrNull() ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少 minute")
        val text = a(arguments, "text") ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少 text")
        val daily = a(arguments, "daily") != "false"
        val id = Sched.add(app, h, m, daily, text)
            ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "添加失败：时间不对、定时任务已满（最多 " + Sched.MAX + " 个），或系统未允许设置闹钟")
        return buildJsonObject { put("id", id) }
    }
}

/** schedule.list：列出定时任务。 */
class SchedListTool(context: Context) : Tool {
    private val app = context.applicationContext
    override val descriptor = sd("schedule.list", "查看定时任务", "列出所有定时任务（编号、时间、内容）。", sch(buildJsonObject { }), ApprovalMode.NEVER, true)

    override fun describeAction(arguments: JsonObject): String = "查看定时任务"

    override fun execute(arguments: JsonObject): JsonObject = buildJsonObject {
        put("tasks", buildJsonArray {
            for (t in Sched.load(app)) add(
                "#" + t.id + " " + t.hour + ":" + t.minute.toString().padStart(2, '0') +
                    (if (t.daily) " 每天 " else " 一次 ") + t.text + (if (t.enabled) "" else "（停着，不会再自动做）") + (if (t.said.isEmpty()) "" else "（上次未执行：" + t.said + "）")
            )
        })
    }
}

/** schedule.remove：删除定时任务。 */
class SchedRemoveTool(context: Context) : Tool {
    private val app = context.applicationContext
    override val descriptor = sd(
        "schedule.remove", "删除定时任务", "按编号删除一个定时任务（编号用 schedule.list 查）。",
        sch(buildJsonObject { put("id", buildJsonObject { put("type", "integer") }) }, listOf("id")),
        ApprovalMode.ALWAYS, false
    )

    override fun describeAction(arguments: JsonObject): String = "删除定时任务 #" + (a(arguments, "id") ?: "?")

    override fun execute(arguments: JsonObject): JsonObject {
        val id = a(arguments, "id")?.toIntOrNull() ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少 id")
        if (Sched.load(app).none { it.id == id }) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这个编号")
        Sched.remove(app, id)
        return buildJsonObject { put("removed", id) }
    }
}
