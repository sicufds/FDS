package app.fds.core.policy

import app.fds.core.policy.BridgeCapabilityReadiness.Provider
import app.fds.core.policy.BridgeCapabilityReadiness.Status
import app.fds.core.tool.Capability
import org.junit.Assert.*
import org.junit.Test

class BridgeCapabilityReadinessTest {
    private val accessibility = setOf(
        Capability.ACCESSIBILITY_SERVICE, Capability.ACCESSIBILITY_INPUT,
        Capability.ACCESSIBILITY_TOUCH, Capability.SCREEN_IMAGE
    )

    @Test fun allCapabilitiesRetainLegacyAvailabilityMatrix() {
        for (cap in Capability.values()) {
            for (enabled in listOf(false, true)) {
                for (online in listOf(false, true)) {
                    val checker = BridgeCapabilityReadiness({ enabled }, { online })
                    val expected = when (cap) {
                        Capability.LAUNCH_APPS -> true
                        Capability.SYSTEM_SETTINGS, Capability.CLIPBOARD -> enabled
                        else -> enabled && online
                    }
                    assertEquals("$cap enabled=$enabled online=$online", expected,
                        checker.snapshot(cap).available)
                }
            }
        }
    }

    @Test fun eachCapabilityUsesOnlyItsLegacyProvider() {
        val calls = mutableListOf<Provider>()
        val checker = BridgeCapabilityReadiness({ true }, { calls += it; true })
        for (cap in Capability.values()) {
            calls.clear()
            val expected = when {
                cap in accessibility -> Provider.ACCESSIBILITY
                cap == Capability.SHIZUKU -> Provider.LEGACY_ADVANCED
                cap == Capability.NOTIFICATIONS -> Provider.NOTIFICATIONS
                else -> Provider.NATIVE
            }
            assertEquals(expected, checker.snapshot(cap).provider)
            assertEquals(if (expected == Provider.NATIVE) emptyList<Provider>() else listOf(expected), calls)
        }
    }

    @Test fun disabledCapabilityNeverProbesOrStartsAProvider() {
        val checker = BridgeCapabilityReadiness({ false }, { error("must not probe a disabled provider") })
        for (cap in Capability.values().filter { it != Capability.LAUNCH_APPS }) {
            assertEquals(Status.USER_DISABLED, checker.snapshot(cap).status)
        }
        assertEquals(Status.READY, checker.snapshot(Capability.LAUNCH_APPS).status)
    }

    @Test fun failedProbeIsNotAvailability() {
        val checker = BridgeCapabilityReadiness({ true }, { throw IllegalStateException("offline") })
        for (cap in accessibility + setOf(Capability.SHIZUKU, Capability.NOTIFICATIONS)) {
            val result = checker.snapshot(cap)
            assertEquals(Status.CHECK_FAILED, result.status)
            assertFalse(result.available)
        }
        val invalidPolicy = BridgeCapabilityReadiness({ error("cannot read setting") }, { true })
        assertEquals(Status.CHECK_FAILED, invalidPolicy.snapshot(Capability.SYSTEM_SETTINGS).status)
    }

    @Test fun availabilityIsLiveAndDoesNotTransferBetweenProviders() {
        var enabled = true
        var online = true
        val checker = BridgeCapabilityReadiness({ enabled }, { it == Provider.ACCESSIBILITY && online })
        assertTrue(checker.snapshot(Capability.ACCESSIBILITY_TOUCH).available)
        assertFalse(checker.snapshot(Capability.SHIZUKU).available)
        online = false
        assertEquals(Status.PROVIDER_OFFLINE, checker.snapshot(Capability.ACCESSIBILITY_TOUCH).status)
        online = true
        enabled = false
        assertEquals(Status.USER_DISABLED, checker.snapshot(Capability.ACCESSIBILITY_TOUCH).status)
        enabled = true
        assertEquals(Status.READY, checker.snapshot(Capability.ACCESSIBILITY_TOUCH).status)
    }
}
