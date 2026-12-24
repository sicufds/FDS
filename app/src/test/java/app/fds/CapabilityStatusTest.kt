package app.fds

import app.fds.core.policy.BridgeCapabilityReadiness.Provider
import app.fds.core.policy.BridgeCapabilityReadiness.Status
import app.fds.core.tool.Capability
import app.fds.relay.RelayLogic
import org.junit.Assert.*
import org.junit.Test

class CapabilityStatusTest {
    @Test fun namesAreUnique() {
        val n = Capability.values().map { CapabilityStatus.name(it) }
        assertEquals(n.size, n.toSet().size)
    }

    @Test fun fixMatchesTheMissingPiece() {
        val f = CapabilityStatus
        assertEquals(CapabilityStatus.Fix.NONE, f.fix(Capability.CLIPBOARD, Provider.NATIVE, Status.READY))
        assertEquals(CapabilityStatus.Fix.PERMISSIONS, f.fix(Capability.CLIPBOARD, Provider.NATIVE, Status.USER_DISABLED))
        assertEquals(CapabilityStatus.Fix.ACCESSIBILITY, f.fix(Capability.SCREEN_IMAGE, Provider.ACCESSIBILITY, Status.PROVIDER_OFFLINE))
        assertEquals(CapabilityStatus.Fix.NOTIFICATIONS, f.fix(Capability.NOTIFICATIONS, Provider.NOTIFICATIONS, Status.PROVIDER_OFFLINE))
        assertEquals(CapabilityStatus.Fix.ADVANCED, f.fix(Capability.SHIZUKU, Provider.LEGACY_ADVANCED, Status.USER_DISABLED))
    }
}
