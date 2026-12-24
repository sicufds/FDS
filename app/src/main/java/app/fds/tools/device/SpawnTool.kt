package app.fds.tools.device

import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * agent.spawn：主 AI 派出最多 3 个帮手并行做事，全部做完把结果交回。
 * 真正怎么跑由 [launcher] 决定（AgentRunner 在云端模式下设置；本地模型模式为 null，不支持）。
 */
class SpawnTool : Tool {
    /** 输入：(角色名, 任务) 列表；输出：给主 AI 的结果文字。 */
    @Volatile
    var launcher: ((List<Pair<String, String>>) -> String)? = null

    override val descriptor = ToolDescriptor(
        id = "agent.spawn", version = 1, name = "派出帮手",
        description = "把一个大任务拆成互相独立的小任务，同时派出 2-3 个帮手并行去做，等它们都做完把结果交给你再汇总。" +
            "tasks 里每项有 role（帮手的名字，如“查价格”）和 task（要它做的具体事，写清楚、自成一体）。" +
            "帮手不能再派帮手；手机屏幕同一时间只有一个帮手能用，其余只能查资料、计算。每个帮手都额外耗 token，只在确实能分头做时才用。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("tasks", buildJsonObject {
                    put("type", "array")
                    put("maxItems", 3)
                    put("items", buildJsonObject {
                        put("type", "object")
                        put("properties", buildJsonObject {
                            put("role", buildJsonObject { put("type", "string"); put("maxLength", 20) })
                            put("task", buildJsonObject { put("type", "string"); put("maxLength", 600) })
                        })
                        put("required", buildJsonArray { add("role"); add("task") })
                    })
                })
            })
            put("required", buildJsonArray { add("tasks") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER, timeoutMs = 300_000, readOnly = false
    )

    private fun parse(a: JsonObject): List<Pair<String, String>> =
        (a["tasks"] as? JsonArray)?.mapNotNull {
            val o = it as? JsonObject ?: return@mapNotNull null
            val r = (o["role"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val t = (o["task"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            r to t
        } ?: emptyList()

    override fun describeAction(arguments: JsonObject): String =
        "派出 " + parse(arguments).size + " 个帮手：" + parse(arguments).joinToString("、") { it.first }

    override fun execute(arguments: JsonObject): JsonObject {
        val tasks = parse(arguments)
        if (tasks.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "tasks 不能为空")
        val run = launcher ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "当前模式不支持派帮手（只有云端模型可以）")
        return buildJsonObject { put("results", run(tasks.take(3))) }
    }
}
