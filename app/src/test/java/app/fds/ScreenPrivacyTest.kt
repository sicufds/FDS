package app.fds

import app.fds.tools.screen.ScreenPrivacy
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenPrivacyTest {
    @After
    fun reset() = ScreenPrivacy.configure("black", emptySet(), emptySet())

    @Test
    fun blacklistBlocksOnlyListedApps() {
        ScreenPrivacy.configure("black", setOf("com.bad.app"), emptySet())
        assertTrue(ScreenPrivacy.isProtected("com.bad.app"))
        assertFalse(ScreenPrivacy.isProtected("com.good.app"))
    }

    @Test
    fun moneyAppsAlwaysBlocked() {
        ScreenPrivacy.configure("black", emptySet(), emptySet())
        assertTrue(ScreenPrivacy.isProtected("com.eg.android.AlipayGphone"))
    }

    @Test
    fun whitelistModeUsesWhiteSet() {
        ScreenPrivacy.configure("white", emptySet(), setOf("com.ok.app"))
        assertFalse(ScreenPrivacy.isProtected("com.ok.app"))
        assertTrue(ScreenPrivacy.isProtected("com.other.app"))
        assertFalse(ScreenPrivacy.isProtected("com.android.systemui"))
        assertFalse(ScreenPrivacy.isProtected("com.huawei.android.launcher"))
        assertFalse(ScreenPrivacy.isProtected("app.fds"))
    }
}
