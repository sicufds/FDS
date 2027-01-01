package app.fds.tools

import app.fds.tools.screen.ScreenPrivacy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenPrivacyTest {
    @org.junit.Test fun pairingMarkersAndBlacklistOverrideSettingsReadException() {
        val guard = app.fds.tools.screen.PairingScreenGuard
        for (text in listOf("无线调试", "Wi-Fi pairing code", "12 34 56", "０００１２３", "123-456"))
            assertTrue(guard.sensitive(text))
        assertFalse(guard.sensitive("Display brightness 60%"))
        val pkg = "com.android.settings"
        ScreenPrivacy.configure(setOf(pkg))
        try {
            assertTrue(ScreenPrivacy.isReadProtected(pkg))
        } finally {
            ScreenPrivacy.configure(emptySet())
        }
    }

    @After fun reset() {
        ScreenPrivacy.configure(emptySet())
        ScreenPrivacy.endTask(); ScreenPrivacy.requester = null;
        ScreenPrivacy.now = { System.currentTimeMillis() }
    }

    /** 由权限判断过的不再问第二遍；金融应用、旧黑名单、能改权限的系统页面照旧。 */
    @Test
    fun cageLeavesOnlyTheLastGuards() {
        ScreenPrivacy.configure(setOf("com.bad"))
        var asked = 0
        ScreenPrivacy.requester = { asked++; null }
        val control = listOf("com.android.settings", "com.google.android.permissioncontroller", "com.android.packageinstaller", "com.hihonor.systemmanager")
        ScreenPrivacy.underCage(true) {
            assertTrue(ScreenPrivacy.requestIfNeeded("com.new")); assertFalse(ScreenPrivacy.isProtected("com.new"))
            for (p in control + "com.bad" + "com.some.bank") assertTrue(p, ScreenPrivacy.isProtected(p))
        }
        assertEquals(0, asked)
        ScreenPrivacy.underCage(false) { assertTrue(ScreenPrivacy.isProtected("com.new")) }
        assertTrue("must not leak", ScreenPrivacy.isProtected("com.new"))
        // 系统页面仍不能直接点
        ScreenPrivacy.configure(emptySet())
        ScreenPrivacy.underCage(true) { for (p in control) assertTrue(p, ScreenPrivacy.isProtected(p)) }
    }

    /** 1.9.135：AI 要用需要另外同意的应用，向用户申请；仅这次任务的授权会收回。 */
    @Test
    fun requestPerTaskAndRevoke() {
        ScreenPrivacy.configure(emptySet())
        var asked = 0
        ScreenPrivacy.requester = { asked++; ScreenPrivacy.GRANT_TASK }
        assertTrue(ScreenPrivacy.requestIfNeeded("com.android.calculator2"))
        assertFalse(ScreenPrivacy.isProtected("com.android.calculator2"))
        assertTrue(ScreenPrivacy.requestIfNeeded("com.android.calculator2"))
        assertEquals(1, asked)                       // 同一任务里不重复问
        ScreenPrivacy.endTask()
        assertTrue(ScreenPrivacy.isProtected("com.android.calculator2"))
    }

    @Test
    fun taskGrantExpires() {
        var t = 0L
        ScreenPrivacy.now = { t }
        ScreenPrivacy.configure(emptySet())
        ScreenPrivacy.requester = { ScreenPrivacy.GRANT_TASK }
        assertTrue(ScreenPrivacy.requestIfNeeded("com.x"))
        t = ScreenPrivacy.TASK_GRANT_MS + 1
        assertTrue(ScreenPrivacy.isProtected("com.x"))
    }

    @Test
    fun neverAskForMoneyOrBlacklist() {
        ScreenPrivacy.configure(setOf("com.bad"))
        var asked = 0
        ScreenPrivacy.requester = { asked++; ScreenPrivacy.GRANT_TASK }
        assertFalse(ScreenPrivacy.requestIfNeeded("com.eg.android.AlipayGphone"))
        assertFalse(ScreenPrivacy.requestIfNeeded("com.bad"))
        assertEquals(0, asked)
    }

    @Test
    fun refusalBlocks() {
        ScreenPrivacy.configure(emptySet()); ScreenPrivacy.requester = { null }
        assertFalse(ScreenPrivacy.requestIfNeeded("com.no")); assertTrue(ScreenPrivacy.isProtected("com.no"))
    }

    @Test
    fun moneyAppsAreProtected() {
        ScreenPrivacy.configure(emptySet())
        assertTrue(ScreenPrivacy.isProtected("com.eg.android.AlipayGphone"))
        assertTrue(ScreenPrivacy.isProtected("com.example.mybank.app"))
        assertTrue(ScreenPrivacy.isProtected("com.paypal.android.p2pmobile"))
    }

    /** 不知道是哪个智能体在用时，只能碰 FDS、桌面和系统界面。 */
    @Test
    fun unknownCallersReachOnlyTheBasics() {
        ScreenPrivacy.configure(emptySet())
        for (x in listOf("com.tencent.mm", "com.android.calculator2")) assertTrue(x, ScreenPrivacy.isProtected(x))
        for (x in listOf("app.fds", "app.fds.android", "com.android.systemui", "com.hihonor.android.launcher")) assertFalse(x, ScreenPrivacy.isProtected(x))
        assertFalse(ScreenPrivacy.isReadProtected("com.android.settings"))
    }
}
