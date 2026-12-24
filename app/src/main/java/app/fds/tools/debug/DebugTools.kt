package app.fds.tools.debug

import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

private fun stringArg(arguments: JsonObject, name: String): String =
    (arguments[name] as? JsonPrimitive)?.contentOrNull ?: ""

private fun singleStringSchema(field: String, maxLength: Int): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", buildJsonObject {
        put(field, buildJsonObject {
            put("type", "string")
            put("maxLength", maxLength)
        })
    })
    put("required", buildJsonArray { add(field) })
    put("additionalProperties", false)
}

/** Test tool: low risk, runs immediately. */
class EchoTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "debug.echo",
        version = 1,
        name = "回声（测试）",
        description = "原样返回收到的消息，用于测试流程。",
        inputSchema = singleStringSchema("message", 200),
        risk = RiskLevel.LOW,
        requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER,
        timeoutMs = 2_000,
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String =
        "回声：" + stringArg(arguments, "message")

    override fun execute(arguments: JsonObject): JsonObject = buildJsonObject {
        put("echo", stringArg(arguments, "message"))
    }
}

/** Test tool: always needs the user's approval before it runs. */
class NeedsApprovalTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "debug.needs_approval",
        version = 1,
        name = "需要批准（测试）",
        description = "每次都需要用户批准，用于测试审批流程。",
        inputSchema = singleStringSchema("note", 100),
        risk = RiskLevel.MEDIUM,
        requiredCapabilities = emptySet(),
        approval = ApprovalMode.ALWAYS,
        timeoutMs = 2_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String =
        "执行「需要批准（测试）」，备注：" + stringArg(arguments, "note")

    override fun execute(arguments: JsonObject): JsonObject = buildJsonObject {
        put("done", true)
        put("note", stringArg(arguments, "note"))
    }
}
