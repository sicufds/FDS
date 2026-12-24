package app.fds.tools.device

import android.content.Context
import app.fds.SocialAccounts
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** social.mark：记下某个社交软件（原版或分身）里登录的是用户的账号还是 AI 自己的账号。每次都要用户点允许。 */
class SocialMarkTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "social.mark", version = 1, name = "标记谁的账号",
        description = "记下一个社交软件里登录的是谁的账号：package=包名，twin=true 表示分身（默认原版），owner=me（用户的）或 ai（你自己的）。" +
            "只在用户告诉你之后调用，不要自己猜；会弹窗让用户确认。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("package", buildJsonObject { put("type", "string"); put("maxLength", 255) })
                put("twin", buildJsonObject { put("type", "boolean") })
                put("owner", buildJsonObject { put("type", "string") })
            })
            put("required", JsonArray(listOf(JsonPrimitive("package"), JsonPrimitive("owner"))))
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM,
        requiredCapabilities = emptySet(),
        approval = ApprovalMode.ALWAYS,
        timeoutMs = 5_000,
        readOnly = false
    )

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    private fun name(pkg: String): String = try {
        val pm = appContext.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg }

    override fun describeAction(arguments: JsonObject): String {
        val pkg = arguments.str("package")
        val twin = arguments.str("twin") == "true"
        val who = if (arguments.str("owner") == SocialAccounts.AI) "AI 自己的账号（AI 可以自己发）" else "你的账号（发送由你按）"
        return "记下：" + name(pkg) + (if (twin) "（分身）" else "（原版）") + "登录的是" + who
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val pkg = arguments.str("package")
        val owner = arguments.str("owner")
        if (pkg.isEmpty() || (owner != SocialAccounts.ME && owner != SocialAccounts.AI)) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "需要 package，owner 只能是 me 或 ai")
        }
        val p = appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val twin = arguments.str("twin") == "true"
        if (owner == SocialAccounts.AI) app.fds.AiAccounts.add(p, pkg, twin, name(pkg)) else app.fds.AiAccounts.remove(p, pkg, twin)
        return buildJsonObject { put("message", "已记下。用户随时可以在 「我的」→ 社交账号 里改。") }
    }
}
