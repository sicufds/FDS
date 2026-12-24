package app.fds.tools.user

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

/**
 * user.ask: the AI asks the user one short question (tap an option, or type). Not a permission prompt:
 * it never grants anything, it only brings the user's answer back to the AI.
 */
class AskUserTool(private val asker: (String, List<String>) -> String?) : Tool {
    override val descriptor = ToolDescriptor(
        id = "user.ask",
        version = 1,
        name = "询问用户",
        description = "遇到不确定、有多个可能的选择、或需要用户拍板时，弹窗问用户一个简短的问题，不要自己猜。" +
            "options 用竖线 | 分隔 2 到 4 个选项让用户点选（如“是|否”）；不给 options 则让用户输入文字。" +
            "问的是图的效果时，把图的工作区路径放在 image，弹窗里会一起显示；你自己看不到图，不要说你看过。一次只问一个问题。不要用它询问密码、验证码等敏感信息。用户可能取消（answered=false）。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("question", buildJsonObject {
                    put("type", "string")
                    put("maxLength", 200)
                })
                put("options", buildJsonObject {
                    put("type", "string")
                    put("maxLength", 200)
                })
                put("image", buildJsonObject {
                    put("type", "string")
                    put("maxLength", 160)
                })
            })
            put("required", buildJsonArray { add("question") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 125_000,
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "询问用户：" + questionOf(arguments)

    override fun execute(arguments: JsonObject): JsonObject {
        val question = questionOf(arguments)
        if (question.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "question is required")
        val options = ((arguments["options"] as? JsonPrimitive)?.contentOrNull ?: "")
            .split('|', '｜')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(4)
        app.fds.OverlayAsker.pendingImage = (arguments["image"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val answer = asker(question, options)
        return buildJsonObject {
            if (answer == null) {
                put("answered", false)
                put("note", "the user cancelled, did not answer in time, or the question box could not be shown")
            } else {
                put("answered", true)
                put("answer", answer.take(300))
            }
        }
    }

    private fun questionOf(arguments: JsonObject): String =
        ((arguments["question"] as? JsonPrimitive)?.contentOrNull ?: "").trim()
}
