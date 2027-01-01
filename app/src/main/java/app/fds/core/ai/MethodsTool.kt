package app.fds.core.ai

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 1.9.59：把方法库也做成工具。不管是 FDS 自己的 AI，还是通过连接接进来的别家 AI，
 * 动手前都可以拿到这类事的做法（FDS = 工具 + 教 AI 怎么用）。
 */
class MethodsTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "methods", version = 1, name = "查做法",
        description = "task 写 fds.help 通读 FDS 环境和授权手册，fds.permissions 查申请方式，fds.environment 查环境。写具体任务查做法，留空列目录。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("task", buildJsonObject { put("type", "string"); put("maxLength", 2000) }) })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 5_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "查做法"

    override fun execute(arguments: JsonObject): JsonObject {
        val task = (arguments["task"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        FdsAgentGuide.lookup(task, android.os.Build.VERSION.SDK_INT)?.let { return it }
        val prefs = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        if (task.isBlank()) return buildJsonObject {
            put("cards", buildJsonArray { Methods.BUILTIN.forEach { add(JsonPrimitive(it.title)) } })
            put("how", "task=fds.help 通读手册，或写具体任务查做法")
        }
        val (cards, text) = Methods.forTask(task, prefs)
        return buildJsonObject {
            if (cards.isEmpty()) put("note", "没有对应的方法卡：按常识做，改文件前先读、说做好前先验证")
            else put("methods", text.trim())
        }
    }
}

internal object FdsAgentGuide {
    fun lookup(task: String, sdk: Int): JsonObject? {
        val key = task.trim()
        if (key !in setOf("fds.help", "fds.environment", "fds.permissions")) return null
        return buildJsonObject {
            put("revision", 1)
            if (key != "fds.permissions") put("environment", buildJsonObject {
                put("androidSdk", sdk)
                put("tools", "以当前会话提供的工具为准。外部连接用 fds_tools 查目录，fds_call 调用。methods 的 task 写具体任务可查做法。")
                put("workspace", "工作区用相对路径 files/a.csv。code.exec 和 code.js 在离线沙箱执行，没有手机终端权限。Shell 可选，不假定已开启。")
                put("files", "file.list 查找，file.read 读取，file.write 写入，file.edit 修改。手机:Download/a.txt、收集箱:名字、我的文件:名字。file.op 可按需导入，用户要求时才导出。改前先读，完成后验证。")
            })
            if (key != "fds.environment") put("permissions", buildJsonObject {
                put("scope", "以下是可能被用户关闭的能力，不代表当前角色已获授权。以 Core 对当前角色和具体动作的裁决为准。")
                put("switches", buildJsonArray {
                    app.fds.tools.user.PermSwitches.ALL.forEach { sw ->
                        add(buildJsonObject {
                            put("id", sw.id)
                            put("title", sw.title)
                            put("requestable", sw.canToggle)
                        })
                    }
                })
                put("request", "任务确实需要且缺少可申请的能力时，可调用 perm.request 请用户打开权限页，不会自动更改。switches 只填必要的 ID，多个用逗号分隔，reason 说明具体用途。仅在会话提供此工具时使用。要反复用到某些应用、文件夹、仓库时，用 trust.request 一次申请；默认只在本次任务有效，用户会反复交办同一类事时才写 level=G 或 T 申请长期，用户可能只给本次任务。")
                put("example", """{"tool":"perm.request","args":{"switches":"files","reason":"读取你指定的下载目录中的表格"}}""")
                put("limits", "手动项由用户设置。仅对话、明确禁止或用户拒绝时，不申请、不换路绕过。未答复也停止。不得代点授权或修改权限。用户调整后仍需检查动作结果。")
            })
        }
    }
}
