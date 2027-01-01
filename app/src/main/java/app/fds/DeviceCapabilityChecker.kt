package app.fds

import app.fds.core.policy.CapabilityChecker
import app.fds.core.policy.BridgeCapabilityReadiness
import app.fds.core.tool.Capability
import app.fds.tools.screen.FdsAccessibilityService

/** 系统条件是否具备：无障碍、通知读取、高级权限服务在不在。智能体能不能用由 CageGate 决定，不在这里。 */
class DeviceCapabilityChecker(
    private val usable: () -> Boolean,
    /** 系统里开关开着、服务却停了（“此服务出现故障”）。 */
    private val a11yBroken: () -> Boolean = { false }
) : CapabilityChecker {
    private val readiness = BridgeCapabilityReadiness(
        userEnabled = { capability ->
            capability == Capability.LAUNCH_APPS || usable()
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
            BridgeCapabilityReadiness.Status.USER_DISABLED -> "后台任务不能操作手机。"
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
