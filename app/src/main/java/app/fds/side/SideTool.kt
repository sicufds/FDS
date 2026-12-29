package app.fds.side

import android.content.Context
import android.os.Build
import app.fds.CageRuntime
import app.fds.core.tool.*
import app.fds.launcher.BuiltInShell
import kotlinx.serialization.json.*

/** display.own：打开、关掉智能体自己的屏幕。打开以后，它的看、点、打开应用都在那块屏幕上。 */
class SideTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor("display.own", 1, "独立屏幕",
        "打开或关闭你自己的屏幕。action=open 之后，你看屏幕、点、滑、输入、打开应用都在这块屏幕上，用户照常用他的手机，互不打断；close 回到用户的屏幕；status 看现在用的是哪块。" +
            "事情要好几步、而用户可能同时在用手机时，先打开它。打开后是空的，先打开要用的应用。做完就关。用户正开着的应用不能搬过来；付款类应用在哪里都不能动。要用 FDS 自带的高级权限服务，安卓 12 以上。",
        buildJsonObject {
            put("type", "object"); put("properties", buildJsonObject { put("action", buildJsonObject { put("type", "string"); put("enum", buildJsonArray { add("open"); add("close"); add("status") }) }) })
            put("required", buildJsonArray { add("action") }); put("additionalProperties", false)
        }, RiskLevel.LOW, setOf(Capability.SHIZUKU), ApprovalMode.NEVER, 20_000, readOnly = false)

    private fun action(a: JsonObject) = (a["action"] as? JsonPrimitive)?.contentOrNull.orEmpty()
    override fun describeAction(arguments: JsonObject) = when (action(arguments)) { "open" -> "打开独立屏幕执行操作，不占用您的屏幕"; "close" -> "关闭独立屏幕，其中的应用一并关闭"; else -> "查看当前使用的屏幕" }

    override fun execute(arguments: JsonObject): JsonObject {
        val who = CageRuntime.caller()?.subject ?: throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "不知道是谁在用，不能打开")
        when (action(arguments)) {
            "open" -> {
                if (!BuiltInShell.supported) throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "独立屏幕需要安卓 12 或以上版本，继续使用用户的屏幕")
                if (!BuiltInShell.ready()) throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "FDS 自带的高级权限服务未运行。告诉用户：到「我的」→ 右上角齿轮 → 工具与扩展 → 高级权限，在最上面启动它。用 Shizuku 或 Root 不行")
                val s = try { SideScreen.open(context, who, app.fds.OnBehalf.name(context, who) ?: app.fds.PersonaStore.shown) } catch (e: Exception) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "未能打开：" + (e.message ?: e.javaClass.simpleName).take(200)) }
                return buildJsonObject { put("on", "own"); put("width", s.metrics.widthPixels); put("height", s.metrics.heightPixels)
                    put("next", "现在是空的，先打开要用的应用")
                    if (Build.VERSION.SDK_INT < 34) put("note", "安卓 14 以前，你点屏幕时用户的键盘可能会收起来。他正在打字就先等等") }
            }
            "close" -> { SideScreen.close(who); return buildJsonObject { put("on", "user"); put("note", "独立屏幕已关闭，后续操作将作用于用户的屏幕") } }
            else -> return buildJsonObject { put("on", if (SideScreen.of(who) != null) "own" else "user") }
        }
    }
}
