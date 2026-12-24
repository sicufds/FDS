package app.fds.tools.user

import android.content.Context
import app.fds.Workspaces
import app.fds.core.tool.Capability
import app.fds.core.tool.ApprovalMode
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
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * 1.9.193 workspace.request：智能体向用户申请一个自己的工作区（手机存储里的 FDS工作区/<名字>）。
 * 用户同意才建；说清用来做什么、大概要多少空间。FDS 不设上限，只提醒手机剩余空间。
 */
class WorkspaceRequestTool(private val context: Context, private val asker: (String, List<String>) -> String?) : Tool {
    override val descriptor = ToolDescriptor(
        id = "workspace.request",
        version = 1,
        name = "申请自己的工作区",
        description = "向用户申请一个只属于你的工作区（手机存储里的文件夹，用户看得到）。要处理的文件多或大、任务要做很久时先申请。" +
            "划好后 code.*、ws.import 等工作区工具都用这个文件夹，没有容量上限；工作区外的文件用 ws.import 复制进来再改，原件不动。" +
            "name 写工作区名（如 语料微调），reason 一句大白话说用途，size_mb 估一下要多少空间。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("name", buildJsonObject { put("type", "string"); put("maxLength", 40) })
                put("reason", buildJsonObject { put("type", "string"); put("maxLength", 150) })
                put("size_mb", buildJsonObject { put("type", "integer") })
            })
            put("required", buildJsonArray { add("name") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 125_000,
        readOnly = true
    )

    private fun s(a: JsonObject, k: String) = ((a[k] as? JsonPrimitive)?.contentOrNull ?: "").trim()

    override fun describeAction(arguments: JsonObject): String = "申请工作区：" + Workspaces.TOP + "/" + Workspaces.safeName(s(arguments, "name"))

    override fun execute(arguments: JsonObject): JsonObject {
        val id = Workspaces.currentId()
        Workspaces.assigned(context, id)?.let { have ->
            return buildJsonObject { put("workspace", have); put("note", "你已经有自己的工作区了，直接用") }
        }
        if (!app.fds.tools.files.FsGuard.hasAllFilesPermission()) throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE,
            "要在手机存储里建工作区，需要先开「所有文件访问」：用 perm.request switches=files 请用户开启")
        val name = Workspaces.safeName(s(arguments, "name"))
        val dir = File(File(app.fds.tools.files.FsGuard.root(), Workspaces.TOP), name)
        val mb = (arguments["size_mb"] as? JsonPrimitive)?.intOrNull ?: 0
        val free = try { app.fds.tools.files.FsGuard.root().usableSpace / (1024L * 1024) } catch (e: Exception) { -1L }
        val reason = s(arguments, "reason")
        val q = app.fds.RemoteCaller.label() + " 想要一个自己的工作区：\n" + Workspaces.TOP + "/" + name +
            (if (reason.isNotEmpty()) "\n用途：$reason" else "") +
            (if (mb > 0) "\n大概需要 $mb MB" else "") +
            (if (free >= 0) "（手机还剩 " + (free / 1024) + " GB）" else "") +
            "\n它只在这个文件夹里写东西，别处的文件会先复制进来再改，原件不动。"
        val ans = asker(q, listOf("同意", "不同意")) ?: ""
        if (ans != "同意") return buildJsonObject {
            put("granted", false)
            put("note", "用户没同意（或没回答），继续用默认工作区，别再追问")
        }
        if (!dir.isDirectory && !dir.mkdirs()) throw ToolException(ErrorCodes.EXECUTION_FAILED, "建不了文件夹：" + dir.path)
        Workspaces.assign(context, id, dir)
        return buildJsonObject {
            put("granted", true)
            put("workspace", Workspaces.TOP + "/" + name)
            put("note", "以后 code.*、ws.import/export 都用这个工作区，没有容量上限")
        }
    }
}
