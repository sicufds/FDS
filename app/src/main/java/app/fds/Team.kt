package app.fds

import android.content.SharedPreferences
import app.fds.core.ai.KeyVault
import app.fds.core.ai.Provider
import app.fds.core.ai.Providers

/** 团队协作的设置：开不开、研究/执行/润色三个角色各用哪个 AI。默认关闭，关闭时一切和以前一样。 */
object Team {
    const val ROLE_RESEARCH = "research"
    const val ROLE_EXEC = "exec"
    const val ROLE_POLISH = "polish"
    const val ROLE_SUP = "sup"

    fun enabled(p: SharedPreferences) = p.getBoolean("team_on", false)

    fun idOf(p: SharedPreferences, role: String): String = p.getString("team_$role", "") ?: ""

    fun polishId(p: SharedPreferences): String = idOf(p, ROLE_POLISH)

    /** 给这个角色的额外要求（用户写的，最多 100 字）。 */
    fun note(p: SharedPreferences, role: String): String = (p.getString("team_note_$role", "") ?: "").trim().take(100)

    /** 角色选的 AI：已开启团队、选了某个云端服务商、并且填过 Key；否则 null（= 这个角色不启用）。 */
    fun target(p: SharedPreferences, vault: KeyVault, role: String): Provider? {
        if (!enabled(p)) return null
        val id = idOf(p, role)
        if (id.isBlank() || id == Providers.CUSTOM) return null
        val prov = Providers.ALL.firstOrNull { it.id == id } ?: return null
        return if (vault.hasKey(Providers.slot(id))) prov else null
    }

    /** 一个角色实际用的 AI：云端服务商、本地模型（local）、网页 AI（web）。 */
    class RoleAi(val id: String, val name: String, val kind: String, val provider: Provider?)

    /**
     * 角色用哪个 AI。本地模型要已选好并能用（localOk）；网页 AI 用“模型”页里选的那个网站，执行角色不支持网页 AI。
     * 没启用团队、没选、Key 或模型不可用，返回 null（这个角色不启用）。
     */
    fun ai(p: SharedPreferences, vault: KeyVault, role: String, localOk: Boolean): RoleAi? {
        if (!enabled(p)) return null
        return when (val id = idOf(p, role)) {
            "" -> null
            "local" -> if (localOk) RoleAi("local", "本地模型", "local", null) else null
            "web" -> if (role == ROLE_EXEC) null else RoleAi("web", "网页 AI", "web", null)
            else -> target(p, vault, role)?.let { RoleAi(it.id, it.name, "cloud", it) }
        }
    }

    fun polishTarget(p: SharedPreferences, vault: KeyVault): Provider? = target(p, vault, ROLE_POLISH)
    fun researchTarget(p: SharedPreferences, vault: KeyVault): Provider? = target(p, vault, ROLE_RESEARCH)
    fun supTarget(p: SharedPreferences, vault: KeyVault): Provider? = target(p, vault, ROLE_SUP)
    fun execTarget(p: SharedPreferences, vault: KeyVault): Provider? = target(p, vault, ROLE_EXEC)
}
