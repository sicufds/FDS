package app.fds

import app.fds.tools.dev.DevMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DevModeTest {
    @Test
    fun repoNames() {
        assertEquals("alice/my-app", DevMode.normalizeRepo("alice/my-app"))
        assertEquals("alice/my-app", DevMode.normalizeRepo("https://github.com/alice/my-app.git"))
        assertEquals("alice/my-app", DevMode.normalizeRepo(" github.com/alice/my-app/ "))
        assertNull(DevMode.normalizeRepo("my-app"))
        assertNull(DevMode.normalizeRepo("a/b/c"))
        assertNull(DevMode.normalizeRepo("a b/c"))
    }

    @Test
    fun wrapHasTheLoop() {
        val t = DevMode.wrap("加个夜间模式", "alice/my-app")
        assertTrue(t.startsWith("加个夜间模式"))
        assertTrue(t.contains("alice/my-app"))
        assertTrue(t.contains("dev.ship"))
        assertTrue(t.contains("最多自己修 " + DevMode.MAX_FIX_ROUNDS + " 轮"))
        assertTrue(DevMode.wrap("x", "").contains("gh.whoami"))
    }
}
