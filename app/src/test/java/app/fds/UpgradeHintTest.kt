package app.fds

import app.fds.core.cage.CageNetworkPolicy.Level
import org.junit.Assert.*
import org.junit.Test

class UpgradeHintTest {
    @Test fun remindsOnlyWhenChangingPermissionsWouldHelp() {
        assertTrue(UpgradeHint.worth(3, Level.Z, false)); assertTrue(UpgradeHint.worth(9, Level.G, false))
        assertFalse(UpgradeHint.worth(2, Level.Z, false)); assertFalse(UpgradeHint.worth(9, Level.Z, true))
        for (l in listOf(Level.CHAT, Level.T, Level.DPM)) assertFalse(UpgradeHint.worth(9, l, false))
    }
}
