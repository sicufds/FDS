package app.fds

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 几方同时在用时，各看各的开关。 */
class SwitchesTest {
    private val none: (String) -> Boolean = { false }
    private val all: (String) -> Boolean = { true }

    @Test fun scheduledTaskDoesNotTakeAwayWhatAPluginHas() {
        assertTrue(Switches.on("allow_read", remote = false, plugin = true, background = true, saved = all))
        assertFalse(Switches.on("allow_read", remote = false, plugin = false, background = true, saved = all))
    }

    @Test fun remoteAiDoesNotOpenTheUsersSwitches() {
        assertTrue(Switches.on("allow_touch", remote = true, plugin = false, background = false, saved = none))
        assertFalse(Switches.on("allow_touch", remote = false, plugin = false, background = false, saved = none))
        assertFalse(Switches.on("allow_clipboard", remote = true, plugin = false, background = false, saved = none))
        // 定时任务正在做时，外部 AI 连上也不会替它打开
        assertFalse(Switches.on("allow_read", remote = false, plugin = false, background = true, saved = none))
    }
}
