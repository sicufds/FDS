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
        Sw("files", "文件管理", listOf("fs.", "doc.", "image."), true, ""),
        Sw("web", "联网查资料", listOf("web."), false, "用户已关闭联网，停止联网操作，不要请求重开"),
        Sw("stage", "桌面特效", listOf("stage."), true, ""),
        Sw("shizuku", "Shizuku 高级权限", listOf("shizuku."), false, "要先启动 FDS 自带的服务（或装好 Shizuku 并授权），请到 「我的」→ 右上角齿轮 → 工具与扩展 → 高级权限 里开"),
        Sw("root", "Root", listOf("root."), false, "要手机已 Root，请到 「我的」→ 右上角齿轮 → 工具与扩展 → 高级权限 里开")
    )

    fun byId(id: String): Sw? = ALL.firstOrNull { it.id == id.trim().lowercase() }

    /** 把 "files, web" 这种写法拆开，只留认识的。 */
    fun parse(raw: String): List<Sw> = raw.split(',', '，', '|', ' ').mapNotNull { byId(it) }.distinct()

    /** 已开启的这些开关，对应哪些工具前缀可以重新给 AI。 */
    fun prefixesFor(enabledCsv: String): List<String> = parse(enabledCsv).flatMap { it.prefixes }

    fun isOn(p: android.content.SharedPreferences, id: String): Boolean = when (id) {
        "files" -> (p.getString("files_mode", "off") ?: "off") != "off"
        "web" -> p.getBoolean("allow_web", true)
        "stage" -> p.getBoolean("allow_stage", false)
        "shizuku" -> p.getBoolean("allow_shizuku", false)
        "root" -> p.getBoolean("root_ok", false)
        else -> false
    }

    fun turnOn(p: android.content.SharedPreferences, id: String) {
        val e = p.edit()
        when (id) {
            "files" -> e.putString("files_mode", "folders")
            // allow_web belongs to user settings only.
            "stage" -> e.putBoolean("allow_stage", true)
        }
        e.apply()
    }
}

/**
 * perm.request：功能开关没开时，AI 在对话里弹一个卡片请用户“一键开启”，不用让用户自己去设置里翻。
 * 开不开完全由用户点；AI 自己改不了开关。
 */
class PermRequestTool(private val context: Context, private val asker: (String, List<String>) -> String?) : Tool {
    override val descriptor = ToolDescriptor(
        id = "perm.request",
        version = 1,
        name = "请求开启功能",
        description = "需要的功能开关没开时用它，弹窗请用户一键开启，不要让用户自己去设置里找。" +
            "switches 可申请 files（文件管理）、stage（桌面特效）。web 默认开启，用户关闭后禁止申请。shizuku、root 只能手动设置。" +
            "reason 用一句大白话说为什么需要。开启开关不代表角色已获操作授权。写代码、GitHub、Excel/PDF 不是开关，用 tools_more 打开 code 组即可。",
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
        val p = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        if (app.fds.core.cage.CageNetworkPolicy.blocksWebRequest(asked.map { it.id }, PermSwitches.isOn(p, "web"))) {
            return buildJsonObject {
                put("enabled", "")
                put("denied", "web")
                put("note", "联网已关闭，本次整组未申请。不要请求重开或换路联网。")
            }
        }
        val already = asked.filter { PermSwitches.isOn(p, it.id) }
        val manual = asked.filter { !it.canToggle && !PermSwitches.isOn(p, it.id) }
        val want = asked.filter { it.canToggle && !PermSwitches.isOn(p, it.id) }
        var enabled = already.map { it.id }
        var answer = ""
        if (want.isNotEmpty()) {
            val reason = str(arguments, "reason")
            val q = "要开启「" + want.joinToString("、") { it.title } + "」吗？" + if (reason.isNotEmpty()) "\n" + reason else ""
            answer = asker(q, listOf("开启", "先不用")) ?: ""
            if (answer == "开启") {
                for (s in want) PermSwitches.turnOn(p, s.id)
                enabled = enabled + want.map { it.id }
            }
        }
        return buildJsonObject {
            put("enabled", enabled.joinToString(","))
            if (want.isNotEmpty()) put("user_said", if (answer.isEmpty()) "没回答" else answer)
            if (manual.isNotEmpty()) put("manual", manual.joinToString("；") { it.title + "：" + it.where })
            put("note", if (want.isNotEmpty() && answer != "开启") "用户没同意，别再追问，换不需要这个功能的办法，或告诉用户缺了它做不了哪一步"
                else "enabled 只列已开启的功能开关，手动项未自动开启。具体操作仍需通过当前角色的权限检查")
        }
    }
}
