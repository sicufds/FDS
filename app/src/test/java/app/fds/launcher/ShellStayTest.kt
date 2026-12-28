package app.fds.launcher

import app.fds.launcher.ShellMain.Once
import org.junit.Assert.*
import org.junit.Test

/** 高级权限的服务断开后要等多久。时间是假的，不真的等。 */
class ShellStayTest {
    private var t = 0L
    private fun h(n: Int) = n * 3_600_000L
    /** 连着闲了 idle，断开，FDS 过了 away 才回来。返回有没有连回来。 */
    private fun night(idle: Long, away: Long, installed: Boolean = true): Boolean {
        t = 1_000; var back = false; var cut = -1L
        ShellMain.keep({ t }, { t += it }, { installed }) {
            if (cut < 0) { t += idle; cut = t; Once.MET } else if (t - cut >= away) { back = true; Once.STOP } else Once.MISSED
        }
        return back
    }

    @Test fun idlingAllNightDoesNotUseUpItsPatience() { assertTrue(night(h(8), 1)); assertTrue(night(h(8), 10_000)); assertTrue(night(h(8), 60_000)) }
    @Test fun fdsClosedAtNightAndOpenedInTheMorning() { assertTrue(night(0, h(9))); assertTrue(night(h(3), h(30))) }
    @Test fun nobodyIsLeftBehind() { assertFalse("更新或卸载后只等半小时", night(h(8), h(1), installed = false)); assertTrue(night(h(8), 10 * 60_000, installed = false)); assertFalse(night(0, h(24 * 4))) }
    @Test fun itSlowsDown() { assertEquals(2_000L, ShellMain.again(0, true)); assertEquals(15_000L, ShellMain.again(120_000, true)); assertEquals(30_000L, ShellMain.again(h(2), true)); assertNull(ShellMain.again(h(2), false)) }
    @Test fun thePageSaysWhy() { assertTrue("系统结束了这个服务" in BuiltInShell.lostText("12-28 03:12", false, true)); assertTrue("USB 调试" in BuiltInShell.lostText("12-28 03:12", true, false)); assertFalse("USB 调试" in BuiltInShell.lostText("x", true, true)) }
}
