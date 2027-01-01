package app.fds

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 手机里的智能体做后台任务时不操作手机，同时在跑的插件和外部 AI 不受影响。 */
class SwitchesTest {
    @Test fun scheduledTaskDoesNotTakeAwayWhatOthersHave() {
        assertFalse(Switches.on(remote = false, plugin = false, background = true))
        assertTrue(Switches.on(remote = false, plugin = true, background = true))
        assertTrue(Switches.on(remote = true, plugin = false, background = true))
        assertTrue(Switches.on(remote = false, plugin = false, background = false))
    }
}
