package app.fds.tools.user

import android.content.Context
import app.fds.AccessRequest
import app.fds.CageRuntime
import app.fds.RemoteCaller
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

/** 一次性申请权限。弹窗、判断和保存都在 [AccessRequest]，这里只是入口；谁在申请由 Core 告诉，不看参数。 */
class TrustRequestTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "trust.request",
        version = 1,
        name = "申请权限",
        description = "一次申请这次任务要用的内容，用户点一次，之后不再逐步询问。多步任务开始前用，只列真正要用的。" +
            "apps 写应用包名或手机上显示的应用名，folders 写手机文件夹（如 Download/安装包），repos 写 所有者/仓库名，sites 写要提交内容的网站。reason 用一句话说用途。" +
            "默认只在本次任务有效。只有用户会反复让你做同一类事时才写 level 申请长期权限：G = 列出的内容长期直接用，T = 除删除等操作外都直接用；" +
            "hours 是时长（1 到 168，0 = 不限时）。用户可能只给本次任务，以返回结果为准。被拒绝后不要再申请。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                for (k in listOf("apps", "folders", "repos", "sites")) put(k, buildJsonObject {
                    put("type", "array"); put("maxItems", 20); put("items", buildJsonObject { put("type", "string"); put("maxLength", 200) }) })
                put("reason", buildJsonObject { put("type", "string"); put("maxLength", 200) })
                put("level", buildJsonObject { put("type", "string"); put("maxLength", 4) })
                put("hours", buildJsonObject { put("type", "integer") })
            })
            put("required", buildJsonArray { add("reason") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER,
        // 弹窗 60 秒，加上本人确认 2 分钟
        timeoutMs = 200_000,
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String =
        (if ((arguments["level"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank()) "申请本次任务的权限" else "申请长期权限") +
            ((arguments["reason"] as? JsonPrimitive)?.contentOrNull?.let { "：" + it.take(100) } ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val who = CageRuntime.caller() ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "无法确认是哪个智能体在申请，请用户在权限管理中设置。")
        // 确认在主线程上进行，要看的是这个任务自己的线程
        val me = Thread.currentThread()
        val r = AccessRequest.run(context, who.subject, RemoteCaller.label(), who.holder, arguments) { !me.isInterrupted }
        return buildJsonObject { put("granted", r.granted); put("note", r.note) }
    }
}
