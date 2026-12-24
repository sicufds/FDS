package app.fds

import app.fds.core.policy.CapabilityChecker
import app.fds.core.policy.BridgeCapabilityReadiness
import app.fds.core.tool.Capability
import app.fds.tools.screen.FdsAccessibilityService

/**
 * Reading the screen needs BOTH the accessibility service switched on in system settings
 * AND the user's own switch (read screen / type text) on the main screen.
 */
class DeviceCapabilityChecker(
    private val screenReadAllowed: () -> Boolean,
    private val typingAllowed: () -> Boolean,
    private val touchAllowed: () -> Boolean,
    private val otherAllowed: (Capability) -> Boolean = { false },
    /** 系统里开关开着、服务却停了（“此服务出现故障”）。 */
    private val a11yBroken: () -> Boolean = { false }
) : CapabilityChecker {
    private val readiness = BridgeCapabilityReadiness(
        userEnabled = { capability ->
            when (capability) {
                Capability.LAUNCH_APPS -> true
                Capability.ACCESSIBILITY_SERVICE -> screenReadAllowed()
                Capability.ACCESSIBILITY_TOUCH -> touchAllowed()
                Capability.ACCESSIBILITY_INPUT -> typingAllowed()
                else -> otherAllowed(capability)
            }
        },
        providerOnline = { provider ->
            when (provider) {
                BridgeCapabilityReadiness.Provider.NATIVE -> true
                BridgeCapabilityReadiness.Provider.ACCESSIBILITY -> FdsAccessibilityService.instance != null
                BridgeCapabilityReadiness.Provider.LEGACY_ADVANCED -> app.fds.tools.shizuku.ShizukuShell.ready()
                BridgeCapabilityReadiness.Provider.NOTIFICATIONS -> app.fds.tools.device.FdsNotificationListener.instance != null
            }
        }
    )

    internal fun snapshot(capability: Capability) = readiness.snapshot(capability)

    override fun isAvailable(capability: Capability): Boolean = readiness.snapshot(capability).available

    override fun explain(capability: Capability): String? {
        val snapshot = readiness.snapshot(capability)
        return when (snapshot.status) {
            BridgeCapabilityReadiness.Status.READY -> null
            BridgeCapabilityReadiness.Status.USER_DISABLED -> "该能力尚未在 FDS 中开启；请由用户决定是否开启。"
            BridgeCapabilityReadiness.Status.CHECK_FAILED -> "能力状态检测失败，暂不可用。"
            BridgeCapabilityReadiness.Status.PROVIDER_OFFLINE -> when (snapshot.provider) {
                BridgeCapabilityReadiness.Provider.ACCESSIBILITY ->
                    if (try { a11yBroken() } catch (_: Exception) { false }) {
                        app.fds.tools.screen.A11yHealth.BROKEN_HINT
                    } else "无障碍服务未连接，请检查系统授权。"
                BridgeCapabilityReadiness.Provider.LEGACY_ADVANCED -> "高级权限服务未连接或未授权。"
                BridgeCapabilityReadiness.Provider.NOTIFICATIONS -> "通知读取服务未连接或未授权。"
                BridgeCapabilityReadiness.Provider.NATIVE -> null
            }
        }
    }
}
