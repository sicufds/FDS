package app.fds.core.kernel

import app.fds.relay.Remember
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

class SelfGuardTest {
    private fun check(id: String, ro: Boolean = false) = HardPolicy.check(id, JsonObject(emptyMap()), "", ro, "other.app", selfUi = SelfGuard.active())

    @Test fun aiCannotActWhilePermissionUiIsVisible() {
        assertNull(check("screen.tap"))
        SelfGuard.during {
            for (id in listOf("screen.tap", "screen.tap_point", "screen.swipe", "screen.type_text", "screen.tap_keys", "screen.long_press")) assertNotNull(id, check(id))
            assertNull(check("screen.back")); assertNull(check("screen.read", true)); assertNull(check("file.write"))
            SelfGuard.during { }
            assertTrue(SelfGuard.active())
        }
        assertFalse(SelfGuard.active())
        runCatching { SelfGuard.during { error("x") } }
        assertFalse(SelfGuard.active())
    }

    @Test fun markingAnAccountAsTheAisIsNeverRemembered() = assertTrue("social.mark" in Remember.ONCE)
}
