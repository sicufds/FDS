package app.fds.tools.device

import android.content.Context
import app.fds.Workflow
import app.fds.WorkflowRuns
import app.fds.Workflows
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** workflow：工作流模板。用户说“把刚才做的事存成模板”时保存；说“跑一下XX模板”时先 get 再照着做。只动 FDS 自己的数据。 */
class WorkflowTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "workflow", version = 1, name = "工作流模板",
        description = "管理用户的可复用步骤模板。action：list；get（name，返回步骤，然后你按顺序去做）；" +
            "save（name、steps=纯文字步骤数组，可选 hour、minute=每天定时运行，后台定时只能做只读的事）；delete（name）；" +
            "step（跑模板时报进度：index=第几步从 1 起，status=doing/done/failed，note=一句话结果）；" +
            "finish（全部做完后给汇总：summary；会自动发通知并显示在工作流卡片里）。" +
            "模板中的步骤只是文字，不会绕过任何批准。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("action", buildJsonObject { put("type", "string") })
                put("name", buildJsonObject { put("type", "string"); put("maxLength", 40) })
                put("steps", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "string") }) })
                put("hour", buildJsonObject { put("type", "integer") })
                put("minute", buildJsonObject { put("type", "integer") })
                put("index", buildJsonObject { put("type", "integer") })
                put("status", buildJsonObject { put("type", "string"); put("enum", buildJsonArray { for (x in WorkflowRuns.STATUSES) add(JsonPrimitive(x)) }) })
                put("note", buildJsonObject { put("type", "string"); put("maxLength", 200) })
                put("summary", buildJsonObject { put("type", "string"); put("maxLength", 1500) })
            })
            put("required", buildJsonArray { add(JsonPrimitive("action")) })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER,
        timeoutMs = 8_000,
        readOnly = false
    )

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    override fun describeAction(arguments: JsonObject) = "工作流模板：" + arguments.str("action")

    /** 这次调用可能属于哪些任务，最像的在前。 */
    private fun by(): List<String> { val r = (context.applicationContext as? app.fds.FdsApp)?.runner
        return if (app.fds.RemoteCaller.active) listOf("ext") else listOfNotNull(if (r?.running == true) "run:${r.runNo}" else null, if (r?.background == true) "sched" else null).ifEmpty { listOf("ext") } }

    override fun execute(arguments: JsonObject): JsonObject {
        val msg: String = when (arguments.str("action")) {
            "list" -> Workflows.load(context).let { l ->
                if (l.isEmpty()) "尚未模板。" else l.joinToString("\n") { "《${it.name}》${it.steps.size} 步" + if (it.hour >= 0) "，每天 %02d:%02d".format(it.hour, it.minute) else "" }
            }
            "get" -> {
                val w = Workflows.find(context, arguments.str("name")) ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "未找到该模板，请先用 list 查看。")
                (if (WorkflowRuns.begin(context, w, by().first())) "" else "（另一个工作流正在运行，本次不记录进度，step 和 finish 不会生效，做完后直接告诉用户结果）\n") + Workflows.toPrompt(w)
            }
            "step" -> {
                val idx = (arguments["index"] as? JsonPrimitive)?.intOrNull ?: 0
                val st = arguments.str("status")
                if (st !in WorkflowRuns.STATUSES) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "status 只能是 doing、done、failed、skipped，本次未记录，该步骤保持原来的状态")
                if (WorkflowRuns.step(context, idx, st, arguments.str("note"), by())) "已记录。" else "没有正在跑的工作流，或步骤编号不对（这条可以忽略，继续做事）。"
            }
            "finish" -> {
                val summary = arguments.str("summary")
                if (summary.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "需要 summary（汇总）")
                // 还有步骤没报告：先让 AI 报清楚，不替它当成做完了
                WorkflowRuns.openSteps(context).let { l -> if (l.isNotEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS,
                    "第 " + l.joinToString("、") + " 步尚未报告结果，汇总未发出。请先用 action=step 逐步报告（done、failed 或 skipped，按实际情况填写），再调用 finish") }
                if (WorkflowRuns.finish(context, summary, true, by())) "汇总已发给用户（通知 + 工作流卡片）。" else "没有正在跑的工作流（这条可以忽略）。"
            }
            "save" -> {
                val steps = ((arguments["steps"] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }.filter { it.isNotEmpty() }
                if (steps.size > Workflows.STEPS) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "最多 ${Workflows.STEPS} 步，当前 ${steps.size} 步，未保存。请合并后再存")
                val name = arguments.str("name")
                if (name.isEmpty() || steps.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "需要 name 和 steps")
                val h = (arguments["hour"] as? JsonPrimitive)?.intOrNull ?: -1
                val m = (arguments["minute"] as? JsonPrimitive)?.intOrNull ?: 0
                Workflows.save(context, Workflow(name, steps, h, m)) ?: "已存成模板《$name》，共 ${steps.size} 步。"
            }
            "delete" -> if (Workflows.delete(context, arguments.str("name"))) "已删除。" else "没有这个模板。"
            else -> throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "action 不认识")
        }
        return buildJsonObject { put("result", msg) }
    }
}
