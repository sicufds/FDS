package app.fds.launcher

/**
 * 高级权限那一端自己的底线：应用一侧就算出错，也不能对 FDS 自己动手、改锁屏或拿到更高的身份。
 * 两边都查：FDS 交出命令之前，和 [ShellMain] 执行之前。只会多拒绝，不会放行 Core 没同意的。
 */
internal object ShellGuard {
    private val WORDS = setOf("dpm", "device_policy", "locksettings", "lock_settings", "su", "reboot", "setenforce", "setprop", "magisk", "dd", "mkfs", "wipe", "recovery",
        "enabled_accessibility_services", "accessibility_enabled", "enabled_notification_listeners", ShellWire.PROOF)
    /** 用户在本机「专用设备」页自己点的那一条。 */
    val OWNER = Regex("dpm set-device-owner app\\.fds\\.android(\\.[a-z]+)?/app\\.fds\\.OwnerReceiver")

    fun refuse(command: String): String? {
        if (OWNER.matches(command)) return null
        if (Regex("app\\.fds\\b").containsMatchIn(command)) return "不能对 FDS 自己执行系统命令"
        val words = command.split(Regex("[^A-Za-z0-9_]+")).toSet()
        return WORDS.firstOrNull { it in words }?.let { "「$it」不在允许的范围内" }
    }
}
