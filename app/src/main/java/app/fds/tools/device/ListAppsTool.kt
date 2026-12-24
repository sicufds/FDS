package app.fds.tools.device

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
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
 * device.list_apps: queries system launcher entries and visible typed profiles, not desktop icons.
 * Read-only; preserves the existing package and scoped visibility boundary.
 */
class ListAppsTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "device.list_apps",
        version = 1,
        name = "查看已安装应用",
        description = "列出应用及系统确认类型的分身（同包名不同 instance_id）。旧系统的明确分身角标只返回兼容提示，不是应用实例身份。打开时传对应 package、twin、instance_id；未识别不等于不存在。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("query", buildJsonObject {
                    put("type", "string")
                    put("maxLength", 60)
                })
            })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 5_000,
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String {
        val q = queryOf(arguments)
        return if (q.isEmpty()) "查看已安装应用" else "查找应用：$q"
    }

    @Suppress("DEPRECATION")
    override fun execute(arguments: JsonObject): JsonObject {
        val query = queryOf(arguments)
        val cloneQuery = Regex("(?i)(分身|双开|clone)").containsMatchIn(query)
        val baseQuery = query.replace(Regex("(?i)(分身|双开|clone|原版)"), "").trim(' ', '（', '）', '(', ')')
        val terms = expandTerms(baseQuery)
        // Scoped/remote callers retain their package-only view. No new profile visibility.
        val scoped = app.fds.core.execution.ScopedResourceContext.active()
        fun allowed(pkg: String) = pkg != appContext.packageName &&
            !app.fds.tools.screen.ScreenPrivacy.isProtected(pkg) &&
            (!scoped || app.fds.core.execution.ScopedResourceContext.allowsScreen(pkg))
        val apps = app.fds.AppLaunch.inventory(appContext, includeClones = !scoped, allowed = ::allowed)
            .filter { allowed(it.pkg) }
        val candidates = if (cloneQuery) apps.filter { it.twin } else apps
        val matched = if (terms.isEmpty()) candidates else candidates.filter { a ->
            terms.any { a.label.lowercase().contains(it) || a.pkg.lowercase().contains(it) }
        }
        // Never substitute an original or unrelated app when a clone was explicitly requested.
        val noMatch = terms.isNotEmpty() && matched.isEmpty()
        val pool = if (noMatch && !cloneQuery) apps else matched
        val shown = pool.take(MAX_APPS)
        return buildJsonObject {
            if (noMatch && !cloneQuery) put("no_match_showing_all_apps", true)
            if (cloneQuery && shown.isEmpty()) put("note", "没有可靠证据的可见分身记录；可能由厂商隐藏。未识别不等于不存在，不要用原版代替。")
            if (!scoped) {
                put("instance_detection", if (android.os.Build.VERSION.SDK_INT >= 35) "system_profile_type" else "legacy_badge_hint_only")
                if (android.os.Build.VERSION.SDK_INT < 35) {
                    put("legacy_profile_badge_hint", app.fds.AppLaunch.legacyBadgeHint(appContext))
                    put("legacy_profile_badge_is_identity", false)
                }
                put("instance_discovery_complete", false)
                put("foreground_instance_verified", false)
            }
            put("total", pool.size)
            put("shown", shown.size)
            put("apps", buildJsonArray {
                for (a in shown) {
                    add(buildJsonObject {
                        put("label", a.label)
                        put("package", a.pkg)
                        if (!scoped) {
                            put("base_label", a.base)
                            put("instance_id", a.id)
                            put("instance_evidence", a.evidence)
                            a.profileSerial?.let { put("profile_serial", it) }
                            put("twin", a.twin)
                            put("instance", if (a.twin) "分身" else "原版")
                        }
                    })
                }
            })
        }
    }

    private fun queryOf(arguments: JsonObject): String =
        ((arguments["query"] as? JsonPrimitive)?.contentOrNull ?: "").trim()

    /** Several words may be given (space or comma separated); common Chinese/English synonyms are added. */
    private fun expandTerms(query: String): List<String> {
        val words = query.lowercase().split(Regex("[\\s,，、|]+")).filter { it.isNotEmpty() }
        val out = LinkedHashSet<String>(words)
        for (w in words) {
            for (group in SYNONYMS) {
                if (group.any { it.contains(w) || w.contains(it) }) out.addAll(group)
            }
        }
        return out.toList()
    }

    private companion object {
        const val MAX_APPS = 80
        val SYNONYMS = listOf(
            listOf("时钟", "闹钟", "世界时间", "时间", "clock", "deskclock"),
            listOf("相机", "拍照", "camera"),
            listOf("设置", "settings"),
            listOf("日历", "calendar"),
            listOf("计算器", "calculator"),
            listOf("录音", "录音机", "recorder"),
            listOf("相册", "图库", "照片", "gallery", "photos"),
            listOf("浏览器", "browser", "chrome"),
            listOf("应用市场", "应用商店", "商店", "market", "store"),
            listOf("短信", "信息", "messages", "mms"),
            listOf("电话", "拨号", "phone", "dialer"),
            listOf("文件", "文件管理", "files"),
            listOf("微信", "wechat", "weixin", "com.tencent.mm"),
            listOf("天气", "weather"),
            listOf("音乐", "music")
        )
    }
}
