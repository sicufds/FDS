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

    /** 开始看屏幕的那一下，让系统不再弹「共享屏幕」；看上了就还原。只由 [app.fds.plugin.LiveScreen] 按用户给那个插件开的开关发出。 */
    val SHARE = Regex("appops set app\\.fds\\.android(\\.[a-z]+)? PROJECT_MEDIA (allow|default)")

    /** far：服务那一端。上面那一条不走普通命令的路，所以应用这一端照样不放行，智能体写了也没用。 */
    fun refuse(command: String, far: Boolean = false): String? {
        if (OWNER.matches(command) || far && SHARE.matches(command)) return null
        if (Regex("app\\.fds\\b").containsMatchIn(command)) return "不能对 FDS 自己执行系统命令"
        val words = command.split(Regex("[^A-Za-z0-9_]+")).toSet()
        return WORDS.firstOrNull { it in words }?.let { "「$it」不在允许的范围内" }
    }
}
