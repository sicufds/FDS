package app.fds

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 按主体划分的权限。主体 = 本地智能体（local:<agentId>）或外部智能体（ext:<connectionId>）。
 * 每个主体独立一套：访问级别、限时信任的到期时间与范围模式、资源列表。
 * 不可授予的操作（支付、凭据、金融应用、代用户在其社交账户发送）不在这里放开，由执行层始终拦截。
 */
object Principals {
    enum class Level(val label: String, val desc: String) {
        CHAT("仅对话", "不能操作设备"),
        ASK("逐项审批", "每次操作均需确认；已授予的工具除外"),
        TRUSTED("限时信任", "在有效期内、范围内的操作无需确认"),
        DELEGATE("完全委托", "除下方列出的资源与高风险操作外，均无需确认。适用于交给 AI 使用的设备")
    }
    enum class Mode(val label: String) { ALLOW("允许列表"), DENY("拒绝列表") }

    data class Policy(
        val level: Level = Level.ASK,
        val until: Long = 0L,
        val mode: Mode = Mode.ALLOW,
        val repos: Set<String> = emptySet(),
        val apps: Set<String> = emptySet(),
        val folders: Set<String> = emptySet()
    ) {
        /** 限时信任到期后自动回到逐项审批。 */
        fun effective(now: Long = System.currentTimeMillis()): Level =
            if (level == Level.TRUSTED && now >= until) Level.ASK else level

        /** 资源是否在范围内：允许列表 = 只有列出的；拒绝列表 = 除列出的以外。 */
        fun covers(kind: String, value: String): Boolean {
            val set = when (kind) { "repo" -> repos; "app" -> apps; "folder" -> folders; else -> return false }
            if (value.isBlank()) return false
            val hit = set.any { value.equals(it, true) ||
                (kind == "folder" && value.startsWith(it.trimEnd('/') + "/")) ||
                (kind == "repo" && !value.contains('/') && it.substringAfter('/').equals(value, true)) }
            return if (mode == Mode.ALLOW) hit else !hit
        }
    }

    data class Principal(val id: String, val name: String, val external: Boolean)

    private const val KEY = "principal_policies"
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    /** 默认项只用于地址（旧方式）连接的外部 AI；本地角色不继承它。 */
    const val DEFAULT = "default"
    fun localId(agentId: String) = "local:$agentId"
    fun has(c: Context, id: String) = all(c).has(id)
    fun externalId(connectionId: String) = "ext:$connectionId"
    /** 本人的另一台手机（配对编号）。规则和外部智能体一样严，但各管各的。 */
    fun deviceId(link: String) = "device:$link"
    /** 不在这台手机里的：外部智能体，或另一台手机。 */
    fun remote(id: String) = id.startsWith("ext:") || id.startsWith("device:")

    /** Only the original built-in role keeps its previous ASK default. */
    internal fun defaultPolicy(id: String): Policy =
        if (id.startsWith("local:") && id != localId(Characters.DEFAULT_ID))
            Policy(level = Level.CHAT) else Policy()

    private val revisions = HashMap<String, Any>()

    /** Immutable identity/policy snapshot, not an execution permit. */
    class LocalPin internal constructor(
        val roleId: String,
        val policy: Policy,
        private val stillCurrent: () -> Boolean
    ) {
        val chatOnly: Boolean get() = policy.effective() == Level.CHAT
        fun live(): Boolean = try { stillCurrent() } catch (_: Exception) { false }
    }

    /** Source is the trusted local UI, never a tool argument or model name. */
    @Synchronized fun pinLocal(c: Context): LocalPin {
        val ctx = c.applicationContext
        val p = prefs(ctx)
        val role = Characters.activeId(p)
        val id = localId(role)
        val stamp = revisions.getOrPut(id) { Any() }
        val policy = get(ctx, id)
        return LocalPin(role, policy) {
            synchronized(this) {
                revisions[id] === stamp && Characters.activeId(p) == role &&
                    role in Characters.ids(p) && get(ctx, id) == policy
            }
        }
    }

    /** 插件的身份快照：插件被删、权限被改，正在跑的这一次立即作废。和当前打开的是哪个智能体无关。 */
    @Synchronized internal fun pinPlugin(c: Context, role: String): LocalPin {
        val ctx = c.applicationContext; val id = localId(role)
        val stamp = revisions.getOrPut(id) { Any() }
        val policy = get(ctx, id)
        return LocalPin(role, policy) { synchronized(this) { revisions[id] === stamp && app.fds.plugin.Plugins.knows(ctx, role) && get(ctx, id) == policy } }
    }

    internal fun pinCurrent(): LocalPin? =
        TaskOutputs.ctx?.let { pinLocal(it) }

    /** 权限有任何改动，正在用旧快照的任务立即失效。 */
    @Synchronized internal fun invalidate(id: String) = invalidateLocal(id)

    private fun invalidateLocal(id: String) {
        if (!id.startsWith("local:")) return
        revisions[id] = Any()
        app.fds.core.kernel.grant.Grants.revokeRole(id.removePrefix("local:"))
    }

    @Synchronized fun get(c: Context, id: String): Policy {
        val o = if (id.startsWith("local:")) {
            try {
                JSONObject(prefs(c).getString(KEY, "{}") ?: "{}").optJSONObject(id)
            } catch (_: Exception) { return Policy(level = Level.CHAT) }
        } else all(c).optJSONObject(id)
        if (o == null) return defaultPolicy(id)
        fun set(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: emptySet()
        return try {
            Policy(
                Level.valueOf(o.getString("level")),
                o.optLong("until", 0L),
                Mode.valueOf(o.optString("mode", "ALLOW")),
                set("repos"), set("apps"), set("folders")
            )
        } catch (_: Exception) {
            if (id.startsWith("local:")) Policy(level = Level.CHAT) else Policy()
        }
    }

    @Synchronized fun put(c: Context, id: String, p: Policy) {
        val safe = p
        val root = all(c)
        root.put(id, JSONObject()
            .put("level", safe.level.name).put("until", safe.until).put("mode", safe.mode.name)
            .put("repos", JSONArray(safe.repos.sorted())).put("apps", JSONArray(safe.apps.sorted()))
            .put("folders", JSONArray(safe.folders.sorted())))
        prefs(c).edit().putString(KEY, root.toString()).apply()
        invalidateLocal(id)
    }

    /** 先删 Cage 记录再锁自己：CageAccess 总是先锁自己再锁这里，反过来会互相等死。 */
    fun remove(c: Context, id: String) {
        CageAccess.remove(c, id)
        synchronized(this) {
            val root = all(c); root.remove(id)
            prefs(c).edit().putString(KEY, root.toString()).apply()
            invalidateLocal(id)
        }
    }

    private fun all(c: Context): JSONObject =
        runCatching { JSONObject(prefs(c).getString(KEY, "{}") ?: "{}") }.getOrDefault(JSONObject())

    /** Explicit app exclusions are hard boundaries for admitted local app launches.
     * An allow-list entry describes trust, not a prohibition on all other apps.
     * DELEGATE already interprets its resource lists as exclusions regardless of mode.
     * Package-level rules intentionally cover both the main app and its clones.
     */
    internal fun explicitlyDeniesApp(p: Policy, packageName: String): Boolean =
        packageName.isNotBlank() && (p.mode == Mode.DENY || p.level == Level.DELEGATE) &&
            p.apps.any { it.equals(packageName, ignoreCase = true) }

    internal fun hasAppExclusions(p: Policy): Boolean = p.apps.any { explicitlyDeniesApp(p, it) }

    // Only these app-facing adapters have a worker-local source/target check.
    internal val appScopedTools = setOf("screen.read", "screen.elements", "screen.scroll", "screen.back",
        "notifications.read", "screen.tap", "screen.type_text", "device.open_app", "device.open_link",
        "device.list_apps", "device.apk_resources", "device.apk_asset", "appdata.read", "appdata.write", "appdata.delete", "app.find")

    // Known opaque routes are not a grant. New members of device-facing families
    // must be reviewed before restricted roles can run them.
    internal fun opaqueAppRoute(id: String): Boolean {
        if (id in appScopedTools) return false
        return id in setOf("code.phone", "code.exec", "code.run", "program.preview", "media",
            "store.search", "fs.open", "fs.share", "share.text", "web.ask_ai", "web.ask_result",
            "diagram.draw", "ui.preview", "perm.request", "dev.ship", "clipboard.read", "clipboard.write") ||
            listOf("screen.", "device.", "app.", "notifications.", "social.", "shizuku.", "root.", "shell.",
                "bridge.", "agent.", "fds.", "ai_app.", "media.", "phone.", "sms.", "alarm.", "timer.",
                "calendar.", "contacts.", "settings.", "map.", "maps.", "mail.", "email.", "browser.",
                "share.", "appdata.", "game.", "intent.", "permission.").any { id.startsWith(it) }
    }
}
