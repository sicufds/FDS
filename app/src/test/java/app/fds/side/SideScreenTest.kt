package app.fds.side

import app.fds.core.cage.Cls
import app.fds.core.cage.ToolEffects
import org.junit.Assert.*
import org.junit.Test

class SideScreenTest {
    @Test fun quotesCannotBreakOut() {
        assertEquals("'a'\\''; reboot; '\\'''", SideScreen.quote("a'; reboot; '"))
        assertEquals("'\$(id) `id`'", SideScreen.quote("\$(id) `id`"))
    }
    @Test fun withoutAnOwnScreenEverythingIsTheUsersScreen() {
        SideScreen.within("local:x") { assertEquals(0, SideScreen.display); assertNull(SideScreen.current()); assertNull(SideScreen.unfit("ai_app.ask")) }
        assertFalse(SideScreen.any)
    }
    @Test fun onlyOpeningNeedsTheAdvancedPermission() {
        assertEquals(setOf(Cls.C2), ToolEffects.of("display.own") { "open" }!!.classes)
        for (a in listOf("close", "status")) assertEquals(setOf(Cls.A), ToolEffects.of("display.own") { a }!!.classes)
    }
    @Test fun screenToolsAreToldWhenTheScreenIsGone() {
        for (t in listOf("screen.tap", "screen.read", "device.open_app", "user.help")) assertTrue(t, SideScreen.onScreen(t))
        for (t in listOf("fs.read", "display.own", "calc.eval", "screen.wait")) assertFalse(t, SideScreen.onScreen(t))
    }
}
