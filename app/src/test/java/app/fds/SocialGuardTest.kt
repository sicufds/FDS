package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SocialGuardTest {
    private val wx = "com.tencent.mm"
    private val x = "com.twitter.android"

    @Test fun sendIsBlockedOnUsersAccount() {
        assertTrue(SocialGuard.blocks("screen.tap", "在 com.tencent.mm 里点击「发送」", wx, own = false, typedHere = false))
        assertTrue(SocialGuard.blocks("screen.tap", "点击「发帖」（按钮）", x, own = false, typedHere = false))
        assertTrue(SocialGuard.blocks("screen.tap", "点击「Post」（按钮）", x, own = false, typedHere = false))
        assertTrue(SocialGuard.blocks("screen.tap", "点击「关注」（按钮）", x, own = false, typedHere = false))
    }

    @Test fun readingAndDraftingStillWork() {
        assertFalse(SocialGuard.blocks("screen.tap", "点击「张三」", wx, own = false, typedHere = false))
        assertFalse(SocialGuard.blocks("screen.tap", "点击「通讯录」（按钮）", wx, own = false, typedHere = true))
        assertFalse(SocialGuard.blocks("screen.scroll", "向上滚动", wx, own = false, typedHere = true))
        // 还没打字时，没有文字的图标可以点（打开搜索、返回……）
        assertFalse(SocialGuard.blocks("screen.tap", "点击「无文字的控件」（图标）", wx, own = false, typedHere = false))
    }

    @Test fun onlyTheKeyMomentIsBlocked() {
        // 图标、按位置的点击不限制
        assertFalse(SocialGuard.blocks("screen.tap", "点击「无文字的控件」（图标）", wx, own = false, typedHere = true))
        assertFalse(SocialGuard.blocks("screen.tap_point", "点击屏幕位置（980，2200）", wx, own = false, typedHere = true))
        // “回复”平时只是打开输入框，打过字以后才是发出去
        assertFalse(SocialGuard.blocks("screen.tap", "点击「回复」", "tv.danmaku.bili", own = false, typedHere = false))
        assertTrue(SocialGuard.blocks("screen.tap", "点击「回复」", x, own = false, typedHere = true))
        assertTrue(SocialGuard.blocks("screen.tap", "点击「Reply」", x, own = false, typedHere = true))
        // Posts 标签页不是 Post 按钮
        assertFalse(SocialGuard.blocks("screen.tap", "点击「Posts」", x, own = false, typedHere = true))
    }

    @Test fun recognisesMoreApps() {
        assertTrue(SocialGuard.known("com.facebook.lite"))
        assertTrue(SocialGuard.known("com.whatsapp.w4b"))
        assertTrue(SocialGuard.known("com.ss.android.ugc.trill.tiktok"))
        assertFalse(SocialGuard.known("com.android.chrome"))
    }

    @Test fun ownAccountsAndOtherAppsAreNotTouched() {
        assertFalse(SocialGuard.blocks("screen.tap", "点击「发送」", wx, own = true, typedHere = true))
        assertFalse(SocialGuard.blocks("screen.tap", "点击「发送」", "com.android.chrome", own = false, typedHere = true))
        assertFalse(SocialGuard.blocks("screen.tap", "点击「发送」", null, own = false, typedHere = true))
    }

    @Test fun typedIsPerApp() {
        SocialGuard.noteTyped(wx, 1_000L)
        assertTrue(SocialGuard.typedHere(wx, 2_000L))
        assertFalse(SocialGuard.typedHere(x, 2_000L))
        assertFalse(SocialGuard.typedHere(wx, 1_000L + 11 * 60_000L))
    }

    @Test fun builtinCardsFoundOnlyForTheRightApp() {
        val all = Playbook.BUILTIN
        assertEquals(2, Playbook.find(all, "微信").size)
        assertEquals("写回复", Playbook.find(all, "微信", "写回复").first().goal)
        assertEquals(2, Playbook.find(all, "X").size)
        assertTrue(Playbook.find(all, "Excel").isEmpty())
        assertTrue(Playbook.find(all, "QQ音乐").isEmpty())
        assertTrue(Playbook.find(all, "微信读书").isEmpty())
        assertEquals(1, Playbook.find(all, "com.facebook.katana").size)
    }
}
