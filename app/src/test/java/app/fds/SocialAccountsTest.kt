package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SocialAccountsTest {
    private val wx = "com.tencent.mm"
    private val S = SocialAccounts

    @Test fun mainAndTwinCanBelongToDifferentPeople() {
        val r = mapOf(wx to S.ME, "$wx#twin" to S.AI)
        assertEquals(S.ME, S.decide(r, false, wx, S.MAIN))
        assertEquals(S.AI, S.decide(r, false, wx, S.TWIN))
        // 分不清是哪个：当成用户的
        assertEquals(S.ME, S.decide(r, false, wx, S.UNKNOWN))
    }

    @Test fun twinFollowsMainUntilMarked() {
        val r = mapOf(wx to S.AI)
        assertEquals(S.AI, S.decide(r, false, wx, S.TWIN))
        assertEquals(S.AI, S.decide(r, false, wx, S.UNKNOWN))
    }

    @Test fun oldSettingsStillWork() {
        assertEquals(S.AI, S.decide(emptyMap(), true, wx, S.UNKNOWN))
        assertEquals(S.ME, S.decide(mapOf(wx to S.ME), true, wx, S.MAIN))
        assertNull(S.decide(emptyMap(), false, wx, S.UNKNOWN))
    }

    @Test fun launchRequestNeverProvesForegroundIdentity() {
        S.noteLaunch("com.twitter.android", true)
        assertEquals(S.UNKNOWN, S.state("com.twitter.android"))
        // 切到桌面、再由用户自己打开：不知道是哪个了
        S.onWindow("app.fds.android", "com.hihonor.android.launcher", System.currentTimeMillis() + 60_000)
        S.onWindow("app.fds.android", "com.twitter.android", System.currentTimeMillis() + 61_000)
        assertEquals(S.UNKNOWN, S.state("com.twitter.android"))
        // FDS 自己的弹窗、输入法不算换应用
        S.noteLaunch("com.twitter.android", false)
        S.onWindow("app.fds.android", "app.fds.android")
        S.onWindow("app.fds.android", "com.baidu.input_huawei")
        S.onWindow("app.fds.android", "com.twitter.android")
        assertEquals(S.UNKNOWN, S.state("com.twitter.android"))
    }

    @Test fun diagnosticUserIdIsNotACloneClassification() {
        val f = BridgeForeground
        val line = "  topResumedActivity=ActivityRecord{1a2b3c u128 com.tencent.mm/.ui.LauncherUI t52}"
        val activity = f.parseResumed(line, wx)!!
        assertEquals(128, activity.userId)
        assertNull(f.parseResumed(line, "com.tencent.mobileqq"))
        val main = BridgeForeground.ProfileBinding(10, "$wx#main", 22, false)
        val clone = BridgeForeground.ProfileBinding(128, "$wx#clone:41", 41, true)
        assertNull(f.matchProfile(activity, listOf(main))) // unknown != clone
        assertEquals(clone, f.matchProfile(activity, listOf(main, clone)))
        val mainActivity = f.parseResumed(line.replace("u128", "u10"), wx)!!
        assertEquals(main, f.matchProfile(mainActivity, listOf(main, clone))) // current profile need not be u0
        assertNull(f.matchProfile(activity, listOf(clone, clone.copy(serial = 42, instanceId = "$wx#clone:42"))))
        assertNull(f.matchProfile(activity, listOf(clone.copy(instanceId = "com.tencent.mobileqq#clone:41"))))
        assertNull(f.matchProfile(activity, listOf(clone.copy(instanceId = "$wx#main"))))
    }

    @Test fun resumedActivityParsingRejectsAmbiguousAndMalformedOutput() {
        val f = BridgeForeground
        val top = "topResumedActivity=ActivityRecord{a1 u0 com.tencent.mm/.ui.LauncherUI t5}"
        val duplicate = top.replace("topResumedActivity=", "mResumedActivity: ")
        assertEquals(f.parseResumed(top, wx), f.parseResumed(top + "\n" + duplicate, wx))
        assertNull(f.parseResumed(top + "\n" + duplicate.replace("u0", "u128"), wx))
        assertNull(f.parseResumed(top + "\n" + duplicate.replace("a1", "a2"), wx))
        assertNull(f.parseResumed(top + "\n" + duplicate.replace("com.tencent.mm", "com.tencent.mobileqq"), wx))
        assertNull(f.parseResumed("topResumedActivity=null\n" + duplicate, wx))
        assertNull(f.parseResumed("bad output u128 com.tencent.mm/.ui.LauncherUI", wx))
        assertNull(f.parseResumed(top + "\nmalformed", wx))
        assertNull(f.parseResumed(top + " ".repeat(6000), wx))
        assertNull(f.parseResumed(top.replace("u0", "u999999999999999999"), wx))
    }

    @Test fun windowObservationRejectsSamePackageSwitchAndStaleGeneration() {
        val f = BridgeForeground
        val a = BridgeForeground.WindowStamp(wx, 11, 5)
        assertEquals(true, f.sameWindow(a, a.copy()))
        assertEquals(false, f.sameWindow(a, a.copy(windowId = 12)))
        assertEquals(false, f.sameWindow(a, a.copy(generation = 6)))
        assertEquals(false, f.sameWindow(a, a.copy(pkg = "com.tencent.mobileqq")))
        assertEquals(false, f.sameWindow(a.copy(windowId = -1), a.copy(windowId = -1)))
        val before = f.generation()
        S.onWindow("app.fds", wx)
        S.onWindow("app.fds", wx)
        assertEquals(before + 2, f.generation())
    }
}
