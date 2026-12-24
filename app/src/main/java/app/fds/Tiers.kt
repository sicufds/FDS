package app.fds

import android.content.SharedPreferences

/** 三档权限：一次选择改好一批开关。Root/Shizuku 不受影响，仍需单独开启。 */
object Tiers {
    const val CHAT = "chat"
    const val DAILY = "daily"
    const val FULL = "full"
    const val ALL = "all"
    const val CUSTOM = "custom"

    private val phone = listOf("allow_read", "allow_type", "allow_touch", "allow_ocr", "allow_settings", "allow_clipboard", "allow_notif")

    fun apply(p: SharedPreferences, tier: String) {
        val e = p.edit()
        val on = tier != CHAT
        for (k in phone) e.putBoolean(k, on)
        val full = tier == FULL || tier == ALL
        e.putBoolean("full_control", tier == ALL)
        e.putBoolean("allow_web", on)
        e.putBoolean("allow_stage", full)
        val cur = p.getString("files_mode", "off") ?: "off"
        e.putString("files_mode", if (full) (if (cur == "all") "all" else "folders") else "off")
        e.apply()
    }

    fun current(p: SharedPreferences): String {
        val phoneAll = phone.all { p.getBoolean(it, false) }
        val phoneNone = phone.none { p.getBoolean(it, false) }
        val web = p.getBoolean("allow_web", true)
        val stage = p.getBoolean("allow_stage", false)
        val files = p.getString("files_mode", "off") ?: "off"
        return when {
            phoneNone && !web && !stage && files == "off" -> CHAT
            phoneAll && web && !stage && files == "off" -> DAILY
            phoneAll && web && stage && files != "off" -> if (p.getBoolean("full_control", false)) ALL else FULL
            else -> CUSTOM
        }
    }
}
