package app.fds.modules

import org.junit.Assert.*
import org.junit.Test

class ModuleGatewayTest {
    @Test fun offHasNoCatalogOrActionsAndSubscriptionIsDisposable() {
        val gateway = ModuleGateway.Off
        val received = mutableListOf<ModuleGateway.Snapshot>()
        val dispose = gateway.observe { received.add(it) }
        assertEquals(gateway.snapshot(), received.single())
        assertFalse(received.single().ready)
        assertTrue(received.single().items.isEmpty())
        dispose()
        dispose()
    }
}
