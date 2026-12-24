package app.fds

import app.fds.tools.screen.TapKeysTool
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TapKeysTest {
    @Test fun keysMatchExactlyAndKnowCommonNames() {
        assertTrue(TapKeysTool.matches("×", null, TapKeysTool.names("*")))
        assertTrue(TapKeysTool.matches(null, "乘", TapKeysTool.names("×")))
        assertTrue(TapKeysTool.matches("AC", null, TapKeysTool.names("c")))
        assertTrue(TapKeysTool.matches("7", null, TapKeysTool.names("7")))
        // “1” 不能按到 “12”，显示屏上的 “896” 也不算 “8”
        assertFalse(TapKeysTool.matches("12", null, TapKeysTool.names("1")))
        assertFalse(TapKeysTool.matches("896", null, TapKeysTool.names("8")))
        // 退格不认“删除”，免得按到别的应用里的删除按钮
        assertFalse(TapKeysTool.matches("删除", null, TapKeysTool.names("⌫")))
    }

    @Test fun glowCoversTheToolsThatMoveThePhone() {
        assertTrue("screen.tap_keys" in WorkingGlow.OPERATING)
        assertTrue("device.open_app" in WorkingGlow.OPERATING)
        assertFalse("screen.read" in WorkingGlow.OPERATING)
    }
}
