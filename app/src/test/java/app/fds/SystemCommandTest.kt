package app.fds

import app.fds.core.command.FdsCommand
import app.fds.core.command.SystemCommand
import app.fds.launcher.ShellGuard
import org.junit.Assert.*
import org.junit.Test

class SystemCommandTest {
    private fun no(s: String) = assertThrows(s, SystemCommand.No::class.java) { SystemCommand.parse(s) }

    @Test fun onlyRegisteredCommandsAreRebuilt() {
        val o = SystemCommand.parse("  adb shell pm   disable-user com.a.b "); assertEquals("pm disable-user --user 0 com.a.b", o.text); assertEquals("com.a.b", o.app); assertFalse(o.reads)
        assertEquals("pm enable --user 0 com.a.b", o.undo(""))
        assertTrue(SystemCommand.parse("dumpsys battery").reads); assertNull(SystemCommand.parse("dumpsys battery").app)
        for (s in listOf("", "id", "sh -c id", "am force-stop a.b;id", "am force-stop a.b && id", "am force-stop \$(id)", "am force-stop a.b a.c", "am force-stop", "am force-stop -h", "dumpsys battery set level 1", "dumpsys notification",
            "pm disable-user --user 10 a.b", "pm uninstall a.b", "pm grant a.b android.permission.CAMERA", "getprop ro.serialno", "getprop", "settings put system a b c", "settings put system a 'b'", "svc power shutdown", "am force-stop a.b\nid", "am force-stop a.b > /x", "dpm set-device-owner a/b")) no(s)
        for (s in SystemCommand.samples("a.b")) assertEquals(s, SystemCommand.parse(s).text)
    }

    @Test fun undoComesFromTheOldState() {
        fun u(c: String, was: String) = SystemCommand.parse(c).undo(was)
        assertEquals("settings put system a_b 5", u("settings put system a_b 9", "5\n")); assertEquals("settings delete system a_b", u("settings put system a_b 9", "null"))
        assertNull("旧值拼不回去就不记", u("settings put system a_b 9", "x; reboot"))
        assertEquals("cmd uimode night yes", u("cmd uimode night no", "Night mode: yes\n")); assertNull(u("cmd uimode night no", "Error"))
        assertEquals("am set-standby-bucket a.b rare", u("am set-standby-bucket a.b restricted", "40\n")); assertEquals("am get-standby-bucket a.b", SystemCommand.parse("am set-standby-bucket a.b rare").before)
    }

    @Test fun theFarSideRefusesFdsAndIdentityChanges() {
        for (s in listOf("am force-stop app.fds.android", "pm clear app.fds.android.securitytest", "settings put secure enabled_accessibility_services x", "dpm remove-active-admin a/b", "cmd device_policy x", "/system/bin/su -c id", "reboot", "locksettings clear",
            "dpm set-device-owner evil.app/.R", "dpm set-device-owner app.fds.android/app.fds.OwnerReceiver; id")) assertNotNull(s, ShellGuard.refuse(s))
        for (s in listOf("dpm set-device-owner app.fds.android/app.fds.OwnerReceiver", "am force-stop a.b", "svc wifi enable", "dumpsys account", "pm list users")) assertNull(s, ShellGuard.refuse(s))
        // 「直接看屏幕」那一条：普通命令的路上照样拒绝，只有服务那一端认；多一个字也不认
        for (on in listOf("allow", "default")) { val s = "appops set app.fds.android PROJECT_MEDIA $on"; assertNotNull(ShellGuard.refuse(s)); assertNull(ShellGuard.refuse(s, true)) }
        for (s in listOf("appops set app.fds.android SYSTEM_ALERT_WINDOW allow", "appops set app.fds.android PROJECT_MEDIA allow; id", "appops set app.fds.evil.x PROJECT_MEDIA allow", "am force-stop app.fds.android")) assertNotNull(s, ShellGuard.refuse(s, true))
        assertTrue(runCatching { SystemCommand.parse("appops set app.fds.android PROJECT_MEDIA allow") }.isFailure)
    }

    @Test fun theCommandGoesToTheRightTool() {
        val seen = ArrayList<String>(); val f = FdsCommand({ t, a -> seen.add("$t $a"); true to "{\"text\":\"好\"}" })
        assertEquals(true to "好", f.run("fds sys pm disable-user --user 0 com.a.b")); assertTrue(f.run("fds sys dumpsys battery").first)
        assertEquals(listOf("system.run {\"command\":\"pm disable-user --user 0 com.a.b\"}", "system.look {\"command\":\"dumpsys battery\"}"), seen)
        val bad = f.run("fds sys pm uninstall com.a.b"); assertFalse(bad.first); assertTrue(bad.second, "pm disable-user" in bad.second); assertEquals(2, seen.size)
        assertTrue("am force-stop" in f.run("fds sys").second); assertTrue("am force-stop" in f.run("fds help sys").second)
        f.readOnly = true; assertFalse(f.run("fds sys am force-stop a.b").first); assertTrue(f.run("fds sys uptime").first)
    }

    @Test fun ownerSetupListsWhatIsInTheWay() {
        assertEquals(emptyList<String>(), OwnerDevice.blockers("User UserInfo{0:机主:c13}:\n  Accounts: 0\n", "Users:\n\tUserInfo{0:机主:c13} running"))
        val b = OwnerDevice.blockers("  Accounts: 2\n    Account {name=me@x.com, type=com.google}\n    Account {name=1, type=com.xiaomi}\n", "UserInfo{0:a:1}\nUserInfo{999:分身:2}")
        assertEquals(2, b.size); assertTrue("com.google、com.xiaomi" in b[0]); assertFalse("不把账号名写出来", "me@x.com" in b[0])
    }
}
