package app.fds.relay

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

/** The legacy address connection is gone; its stored secret, switch and grants must be wiped. */
class RelayResetDeviceTest {
    @Test fun rotateClearsSavedGrantAndLeavesRelayOff() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("app.fds.android.securitytest", context.packageName)
        val p = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val secure = context.getSharedPreferences("fds_secure", Context.MODE_PRIVATE)
        val token = "synthetic_relay_device_test"
        val kept = "synthetic_other_slot"
        try {
            check(p.edit().putString("relay_url", "wss://relay.invalid/phone/synthetic")
                .putString("relay_always", "screen.tap@123456789").putBoolean("relay_on", true).commit())
            check(secure.edit().putString(token, "x").putString(kept, "y").commit())
            LegacyRelayCleanup.run(context)
            for (k in listOf("relay_url", "relay_always", "relay_on")) assertFalse(k, p.contains(k))
            assertFalse(secure.contains(token))
            assertEquals("y", secure.getString(kept, null))
            LegacyRelayCleanup.run(context) // idempotent
            assertTrue(secure.contains(kept))
        } finally {
            check(p.edit().remove("relay_url").remove("relay_always").remove("relay_on").commit())
            check(secure.edit().remove(token).remove(kept).commit())
        }
    }
}
