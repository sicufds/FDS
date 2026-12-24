package app.fds

import android.content.SharedPreferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 社交软件里登录的是谁的账号：用户的（me）还是 AI 自己的（ai）。原版和分身分开记。
 * 应用身份、前台观察和账号授权是不同事实。Bridge 的诊断性 profile 线索
 * 不作为发送/操作许可；原版与分身归属不一致、没有强验证时以用户账号处理。
 */
object SocialAccounts {
    const val KEY = "social_roles"
    const val ME = "me"
    const val AI = "ai"
    const val MAIN = 0
    const val TWIN = 1
    const val UNKNOWN = -1

    fun key(pkg: String, twin: Boolean) = if (twin) "$pkg#twin" else pkg

    fun roles(p: SharedPreferences): Map<String, String> = try {
        (Json.parseToJsonElement(p.getString(KEY, "{}") ?: "{}") as JsonObject)
            .mapValues { (it.value as? JsonPrimitive)?.contentOrNull ?: "" }.filterValues { it == ME || it == AI }
    } catch (e: Exception) { emptyMap() }

    @Synchronized
    fun setRole(p: SharedPreferences, pkg: String, twin: Boolean, role: String) {
        val m = roles(p).toMutableMap()
        m[key(pkg, twin)] = if (role == AI) AI else ME
        p.edit().putString(KEY, JsonObject(m.mapValues { JsonPrimitive(it.value) }).toString()).apply()
    }

    /** 纯逻辑：这一刻算谁的账号。null = 还没标记。legacyAi = 旧版“AI 自己的账号”里勾过（或整台手机是 AI 的）。 */
    fun decide(roles: Map<String, String>, legacyAi: Boolean, pkg: String, state: Int): String? {
        val a = roles[key(pkg, false)] ?: if (legacyAi) AI else null
        // 分身没单独标过，就跟原版一样
        val b = roles[key(pkg, true)] ?: a
        return when (state) {
            MAIN -> a
            TWIN -> b
            else -> if (a == b) a else ME
        }
    }

    fun effective(p: SharedPreferences, pkg: String): String? {
        val r = roles(p)
        val legacy = OwnAccounts.whole(p) || pkg in OwnAccounts.apps(p)
        val main = decide(r, legacy, pkg, MAIN)
        // A diagnostic activity record is not a verified foreground account.
        // Preserve the existing package-wide declaration when roles agree; otherwise fail closed.
        if (main == decide(r, legacy, pkg, TWIN)) return main
        return decide(r, legacy, pkg, UNKNOWN)
    }

    fun label(state: Int) = when (state) { MAIN -> "原版"; TWIN -> "分身"; else -> "" }

    // ---------- 诊断性前台观察（不是账号授权） ----------

    /** A launch request invalidates observations; it does not prove which instance is visible. */
    fun noteLaunch(pkg: String, twin: Boolean) { BridgeForeground.invalidate() }

    /** The existing accessibility callback fires on window-state changes, including same-package switches. */
    fun onWindow(self: String, pkg: String, now: Long = System.currentTimeMillis()) {
        // FDS 的悬浮球、边框、提示浮在别的应用上面，前台没有变；FDS 自己的页面打开时照常作废
        if (pkg == self && !OwnScreens.visible()) return
        BridgeForeground.invalidate(pkg)
    }

    /** Candidate for legacy account display/accounting, never used to authorize a different role. */
    fun state(pkg: String): Int {
        val hint = BridgeForeground.profileHint(pkg) ?: return UNKNOWN
        return if (hint.twin) TWIN else MAIN
    }
}
