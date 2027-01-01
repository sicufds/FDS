package app.fds.tools

import app.fds.launcher.LiftFingers
import app.fds.tools.screen.StuckFingers
import org.junit.Assert.*
import org.junit.Test

class StuckFingersTest {
    /** 一下接一下地点不算同时按着；真正同时按着的才数。 */
    @Test fun countsFingersThatAreDownTogether() {
        assertEquals(0, StuckFingers.together(emptyList())); assertEquals(1, StuckFingers.together(listOf(0L to 20L, 30L to 50L, 60L to 80L)))
        assertEquals(2, StuckFingers.together(listOf(0L to 20L, 0L to 20L, 30L to 50L, 30L to 50L))); assertEquals(3, StuckFingers.together(listOf(0L to 100L, 10L to 50L, 49L to 60L)))
    }
    /** 先试知道的那一组，再试常见的；每组只试一次。 */
    @Test fun triesTheKnownFingersFirst() {
        assertEquals(listOf(1, 3), LiftFingers.groups(listOf(3, 1, 1)).first()); assertEquals(listOf(0, 1), LiftFingers.groups(listOf(0, 1)).first())
        for (g in listOf(listOf(0, 1), emptyList(), listOf(2))) LiftFingers.groups(g).let { assertEquals(it.distinct(), it); assertTrue(listOf(0, 1) in it && listOf(0) in it && it.none { x -> x.isEmpty() }) }
        assertTrue(Regex("app_process -Djava\\.class\\.path=[\\w/=.~+-]+ /system/bin app\\.fds\\.launcher\\.LiftFingers( [0-9](,[0-9])*)+").matches(LiftFingers.command("/data/app/~~a_b==/app.fds-x==/base.apk", listOf(0, 1))))
    }
}
