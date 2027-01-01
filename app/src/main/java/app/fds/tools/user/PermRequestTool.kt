package app.fds.tools.user

import android.content.Context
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

/** 1.8.18：AI 能请求打开的开关（纯逻辑，方便测试）。只是“请求”，开不开由用户在弹窗里点。 */
object PermSwitches {
    class Sw(val id: String, val title: String, val prefixes: List<String>, val canToggle: Boolean, val where: String)

    val ALL = listOf(
        Sw("files", "手机文件", listOf("fs.", "doc.", "image."), true, ""),
        Sw("web", "联网查资料", listOf("web."), false, "用户已关闭联网，停止联网操作，不要请求重开"),
        Sw("shizuku", "系统命令", listOf("shizuku."), true, ""),
        Sw("root", "Root", listOf("root."), false, "要手机已 Root，请到 「我的」→ 右上角齿轮 → 工具与扩展 → 高级权限 里开")
    )

    fun byId(id: String): Sw? = ALL.firstOrNull { it.id == id.trim().lowercase() }

    /** 把 "files, web" 这种写法拆开，只留认识的。 */
    fun parse(raw: String): List<Sw> = raw.split(',', '，', '|', ' ').mapNotNull { byId(it) }.distinct()

    /** 已开启的这些开关，对应哪些工具前缀可以重新给 AI。 */
    fun prefixesFor(enabledCsv: String): List<String> = parse(enabledCsv).flatMap { it.prefixes }

    /** subject：正在申请的智能体。 */
    fun isOn(c: Context, subject: String, id: String): Boolean = try { app.fds.CageAccess.enforcementRecord(c, subject)?.let { r -> when (id) {
        "files" -> app.fds.Ability.shown(r, app.fds.core.cage.Cls.D2) != app.fds.core.cage.ToolEffects.Rule.DENY
        "web" -> r.network
        "shizuku" -> app.fds.Ability.shown(r, app.fds.core.cage.Cls.C2) != app.fds.core.cage.ToolEffects.Rule.DENY
        "root" -> c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getBoolean("root_ok", false)
        else -> false } } == true } catch (_: Exception) { false }
}

/**
 * perm.request：某项能力被关闭时，请用户打开权限页自己决定。只打开页面，不更改任何设置。
 */
class PermRequestTool(private val context: Context, private val asker: (String, List<String>) -> String?) : Tool {
    override val descriptor = ToolDescriptor(
        id = "perm.request",
        version = 1,
        name = "请求开启功能",
        description = "需要的能力被关闭时，询问用户是否打开你的权限页。只打开页面，由用户决定是否调整，不会自动更改。" +
            "switches 可申请 files（手机文件）、shizuku（系统命令）。web 被关闭后禁止申请。root 只能手动设置。" +
            "reason 用一句大白话说为什么需要。写代码、GitHub、Excel/PDF 不是开关，用 tools_more 打开 code 组即可。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("switches", buildJsonObject { put("type", "string"); put("maxLength", 100) })
                put("reason", buildJsonObject { put("type", "string"); put("maxLength", 150) })
            })
            put("required", buildJsonArray { add("switches") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 125_000,
        readOnly = true
    )

    private fun str(a: JsonObject, k: String) = ((a[k] as? JsonPrimitive)?.contentOrNull ?: "").trim()

    override fun describeAction(arguments: JsonObject): String = "请求开启：" + PermSwitches.parse(str(arguments, "switches")).joinToString("、") { it.title }

    override fun execute(arguments: JsonObject): JsonObject {
        val raw = str(arguments, "switches")
        val asked = PermSwitches.parse(raw)
        if (asked.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS,
            "没有这个开关：$raw。可用：files、web、stage、shizuku、root。写代码/GitHub/Excel 不是开关，用 tools_more 打开 code 组。")
        val who = app.fds.CageRuntime.caller()?.subject ?: throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "无法确认是哪个智能体在申请")
        val on = asked.filter { PermSwitches.isOn(context, who, it.id) }
        if (app.fds.core.cage.CageNetworkPolicy.blocksWebRequest(asked.map { it.id }, asked.none { it.id == "web" } || on.any { it.id == "web" })) {
            return buildJsonObject {
                put("enabled", "")
                put("denied", "web")
                put("note", "联网已关闭，本次整组未申请。不要请求重开或换路联网。")
            }
        }
        val manual = asked.filter { !it.canToggle && it !in on }
        val want = asked.filter { it.canToggle && it !in on }
        var answer = ""
        if (want.isNotEmpty()) {
            val reason = str(arguments, "reason")
            answer = asker("该智能体当前不能使用「" + want.joinToString("、") { it.title } + "」。是否打开权限页进行调整？" + if (reason.isNotEmpty()) "\n用途：" + reason else "", listOf("打开权限页", "暂不")) ?: ""
            if (answer == "打开权限页") android.os.Handler(android.os.Looper.getMainLooper()).post { try { app.fds.FdsNav.open(context, "toolbox") } catch (_: Exception) { } }
        }
        return buildJsonObject {
            put("enabled", on.joinToString(",") { it.id })
            if (want.isNotEmpty()) put("user_said", if (answer.isEmpty()) "未回答" else answer)
            if (manual.isNotEmpty()) put("manual", manual.joinToString("；") { it.title + "：" + it.where })
            put("note", if (want.isEmpty()) "enabled 列出的能力未被禁止，具体操作仍需通过权限检查" else if (answer != "打开权限页") "用户没同意，别再追问，换不需要这个能力的办法，或告诉用户缺了它无法执行哪一步"
                else "已打开权限页，尚未更改任何设置。用户保存新权限后，本次任务会停止，需要重新提交。请先结束本次任务并告诉用户。")
        }
    }
}
