package app.fds.core.policy

import app.fds.core.tool.Capability

/**
 * Bridge device-readiness layer. This is deliberately not a Grant, and READY
 * never admits an action: PolicyEngine / RequestCoordinator still do that.
 * Keep current capabilities and providers until a new provider is verified.
 */
internal class BridgeCapabilityReadiness(
    private val userEnabled: (Capability) -> Boolean,
    private val providerOnline: (Provider) -> Boolean
) {
    enum class Provider { NATIVE, ACCESSIBILITY, LEGACY_ADVANCED, NOTIFICATIONS }
    enum class Status { READY, USER_DISABLED, PROVIDER_OFFLINE, CHECK_FAILED }
    data class Snapshot(val provider: Provider, val status: Status) {
        val available: Boolean get() = status == Status.READY
    }

    private fun providerFor(capability: Capability): Provider = when (capability) {
        Capability.LAUNCH_APPS, Capability.SYSTEM_SETTINGS, Capability.CLIPBOARD -> Provider.NATIVE
        Capability.ACCESSIBILITY_SERVICE, Capability.ACCESSIBILITY_INPUT,
        Capability.ACCESSIBILITY_TOUCH, Capability.SCREEN_IMAGE -> Provider.ACCESSIBILITY
        Capability.SHIZUKU -> Provider.LEGACY_ADVANCED
        Capability.NOTIFICATIONS -> Provider.NOTIFICATIONS
    }

    /** Read current state. Never start, request or escalate a provider here. */
    fun snapshot(capability: Capability): Snapshot {
        val provider = providerFor(capability)
        val state = try {
            when {
                capability == Capability.LAUNCH_APPS -> Status.READY
                !userEnabled(capability) -> Status.USER_DISABLED
                provider == Provider.NATIVE -> Status.READY
                providerOnline(provider) -> Status.READY
                else -> Status.PROVIDER_OFFLINE
            }
        } catch (_: Exception) {
            // Do not turn a failed availability probe into permission.
            Status.CHECK_FAILED
        }
        return Snapshot(provider, state)
    }
}
