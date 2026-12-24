package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeAllowTest {
    @Test fun addRemoveAllow() {
        var raw = ""
        raw = BridgeAllow.add(raw, "com.a")
        raw = BridgeAllow.add(raw, "com.b")
        assertTrue(BridgeAllow.isAllowed(raw, "com.a"))
        raw = BridgeAllow.remove(raw, "com.a")
        assertFalse(BridgeAllow.isAllowed(raw, "com.a"))
        assertTrue(BridgeAllow.isAllowed(raw, "com.b"))
    }
    @Test fun unknownCallerNeverAllowed() {
        assertFalse(BridgeAllow.isAllowed("com.a", null))
        assertFalse(BridgeAllow.isAllowed("com.a", ""))
    }
    @Test fun referrer() {
        assertEquals("com.x.y", BridgeAllow.callerFromReferrer("android-app://com.x.y"))
        assertNull(BridgeAllow.callerFromReferrer("https://evil.com/a"))
        assertNull(BridgeAllow.callerFromReferrer(null))
    }
    @Test fun pendingHasSource() {
        val t = BridgeAllow.pendingText("账单", " 内容 ", "com.a")
        assertTrue(t.startsWith("【来自应用 com.a：账单】"))
        assertTrue(t.endsWith("内容"))
    }
}
