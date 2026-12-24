package app.fds.tools.shizuku

import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.screen.ScreenPrivacy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

// A fixed set of Shizuku-powered actions. The command text is always built here from checked values.

private fun schema(props: JsonObject, required: List<String>): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", props)
    put("required", buildJsonArray { for (r in required) add(r) })
    put("additionalProperties", false)
}

private fun str(max: Int): JsonObject = buildJsonObject {
    put("type", "string")
    put("maxLength", max)
}

private fun run(command: String): String {
    try {
        val (code, text) = ShizukuShell.run(command)
        if (code != 0) throw ToolException(ErrorCodes.EXECUTION_FAILED, "the command failed: " + text.take(200))
        return text
    } catch (e: ToolException) {
        throw e
    } catch (e: Throwable) {
        throw ToolException(ErrorCodes.EXECUTION_FAILED, "Shizuku could not run it")
    }
}

private val PACKAGE_RE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

/** shizuku.force_stop */
class ForceStopTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "shizuku.force_stop", version = 1, name = "强制停止应用",
        description = "强制停止一个应用（package 是包名，先用 device.list_apps 查准确包名）。需要 Shizuku。",
        inputSchema = schema(buildJsonObject { put("package", str(120)) }, listOf("package")),
        risk = RiskLevel.MEDIUM,
        requiredCapabilities = setOf(Capability.SHIZUKU),
        approval = ApprovalMode.ALWAYS, timeoutMs = 10_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String =
        "强制停止应用：" + ((arguments["package"] as? JsonPrimitive)?.contentOrNull ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val pkg = (arguments["package"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (!PACKAGE_RE.matches(pkg)) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "not a valid package name")
        if (pkg == "app.fds.android" || ScreenPrivacy.isProtected(pkg)) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "this app cannot be stopped from here")
        }
        run("am force-stop $pkg")
        return buildJsonObject { put("stopped", pkg); put("verified", false) }
    }
}

/** shizuku.set_radio */
class SetRadioTool : Tool {
    private val kinds = mapOf(
        "wifi" to ("svc wifi " to ""),
        "bluetooth" to ("svc bluetooth " to ""),
        "data" to ("svc data " to ""),
        "airplane" to ("cmd connectivity airplane-mode " to "")
    )

    override val descriptor = ToolDescriptor(
        id = "shizuku.set_radio", version = 1, name = "开关网络",
        description = "打开或关闭 WLAN、蓝牙、移动数据、飞行模式。kind 可选 wifi、bluetooth、data、airplane；on=true 开启。注意：关掉 WLAN 或数据会让 AI 自己断网，只在用户明确要求时才用。需要 Shizuku。",
        inputSchema = schema(
            buildJsonObject { put("kind", str(12)); put("on", buildJsonObject { put("type", "boolean") }) },
            listOf("kind", "on")
        ),
        risk = RiskLevel.MEDIUM,
        requiredCapabilities = setOf(Capability.SHIZUKU),
        approval = ApprovalMode.ALWAYS, timeoutMs = 10_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String {
        val on = (arguments["on"] as? JsonPrimitive)?.booleanOrNull == true
        return (if (on) "打开" else "关闭") + "：" + ((arguments["kind"] as? JsonPrimitive)?.contentOrNull ?: "")
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val kind = (arguments["kind"] as? JsonPrimitive)?.contentOrNull?.trim()
        val on = (arguments["on"] as? JsonPrimitive)?.booleanOrNull
            ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "on must be true or false")
        val base = kinds[kind]?.first
            ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "kind must be wifi, bluetooth, data or airplane")
        val word = if (kind == "airplane") (if (on) "enable" else "disable") else (if (on) "enable" else "disable")
        run(base + word)
        return buildJsonObject { put("kind", kind ?: ""); put("on", on); put("verified", false) }
    }
}

/** shizuku.list_packages: every installed app's package name, including hidden system ones. */
class ListAllPackagesTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "shizuku.list_packages", version = 1, name = "列出全部应用包名",
        description = "列出手机上所有应用的包名（含系统隐藏应用）。可用 query 只保留包含该文字的包名。需要 Shizuku。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("query", str(40)) })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.SHIZUKU),
        approval = ApprovalMode.NEVER, timeoutMs = 10_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "列出全部应用包名"

    override fun execute(arguments: JsonObject): JsonObject {
        val query = (arguments["query"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase().orEmpty()
        val names = run("pm list packages").lines()
            .map { it.removePrefix("package:").trim() }
            .filter { it.isNotEmpty() && (query.isEmpty() || query in it.lowercase()) }
            .take(200)
        return buildJsonObject {
            put("count", names.size)
            put("packages", buildJsonArray { for (n in names) add(n) })
        }
    }
}
