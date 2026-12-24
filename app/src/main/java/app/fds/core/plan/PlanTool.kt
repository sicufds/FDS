package app.fds.core.plan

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
 * plan.run：把整个屏幕任务写成一份计划，交给手机一步步执行（见 PlanRunner）。
 * 由任务循环直接执行：计划里每一步都走原来的工具，安全闸和批准照旧。
 */
class PlanTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "plan.run", version = 1, name = "按计划操作手机",
        description = "把整个手机操作任务一次写成计划，FDS 在手机上一步步执行并核对，不用每点一下都问你。" +
            "steps 是数组，每步 {do:…}：open(app 应用名或包名) | tap(target 按钮上的字) | type(text) | keys(keys 连按的键，如 [\"AC\",\"1\",\"2\",\"×\",\"1\",\"3\",\"=\"]) | " +
            "scroll(dir up/down, until 滚到看见的字) | back | wait(appears 或 gone, timeout 秒) | expect(any 期望看到的字，没看到只记下) | assert(any 必须看到) | " +
            "read(pattern 正则, into 变量名) | set(var, value) | if_seen(text, then:[步骤], else:[步骤]) | loop(steps, until, max) | call(tool, args)。" +
            "每步可加 optional:true（可省略）、retry:次数。字符串里写 {变量名} 会替换。answer 是做完后给用户的话（可用 {变量}），全部成功就直接交给用户。" +
            "失败时返回第几步、期望什么、现在屏幕上有什么，你只为剩下的步骤重写计划。弹窗用 if_seen 处理，付款发送删除会被安全闸拦下等用户。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("goal", buildJsonObject { put("type", "string") })
                put("steps", buildJsonObject { put("type", "array"); put("items", buildJsonObject { put("type", "object") }) })
                put("answer", buildJsonObject { put("type", "string") })
            })
            put("required", buildJsonArray { add("steps") })
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.ACCESSIBILITY_TOUCH),
        approval = ApprovalMode.NEVER,
        timeoutMs = 200_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String =
        "按计划操作手机：" + ((arguments["goal"] as? JsonPrimitive)?.contentOrNull ?: "").take(60)

    /** 只能由任务循环执行（那里每一步都过安全闸）；从别处直接调用一律拒绝。 */
    override fun execute(arguments: JsonObject): JsonObject =
        throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "plan.run 只能在 FDS 的任务里用")
}
