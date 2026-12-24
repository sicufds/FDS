package app.fds.core.cage

import org.junit.Assert.*
import org.junit.Test

class TouchTargetTest {
    private val own = "app.fds"
    private val calc = "com.hihonor.calculator"
    private val shot = "com.hihonor.HnMultiScreenShot"
    private fun box(l: Int, t: Int, r: Int, b: Int): (Int, Int) -> Boolean = { x, y -> x in l until r && y in t until b }
    private val app = Pane(TouchTarget.APP, calc, 1)
    private val only: (String) -> Boolean = { TouchTarget.systemUi(it) || it == calc }
    private fun blocker(vararg p: Pane, strict: Boolean = false, x: Int = 100, y: Int = 100) = TouchTarget.blocker(p.toList(), x, y, own, strict, only)

    @Test fun aSystemToolOnTopIsInFrontAndTakesTheTap() {
        val tool = Pane(TouchTarget.SYSTEM, shot, 9, share = 0.9f)
        assertEquals(setOf(calc, shot), TouchTarget.front(listOf(app, tool), own, false))
        assertEquals(shot, blocker(app, tool))
        // 小窗口正在接收操作时也算在前面
        assertEquals(setOf(calc, shot), TouchTarget.front(listOf(app, tool.copy(share = 0.01f, active = true)), own, false))
        assertNull(blocker(app))
    }

    @Test fun aSmallFloatingWindowOnlyBlocksWhereItIs() {
        val small = Pane(TouchTarget.SYSTEM, "com.music.lyrics", 9, share = 0.05f, holds = box(0, 0, 200, 200))
        assertEquals(setOf(calc), TouchTarget.front(listOf(app, small), own, false))
        assertEquals("com.music.lyrics", blocker(app, small)); assertNull(blocker(app, small, x = 500, y = 900))
    }

    @Test fun ownShieldStepsAsideButTheFloatingBallDoesNot() {
        val shield = Pane(TouchTarget.OVERLAY, own, 20); val ball = Pane(TouchTarget.SYSTEM, own, 21, share = 0.02f, holds = box(0, 0, 200, 200))
        assertNull(blocker(app, shield)); assertEquals(own, blocker(app, shield, ball)); assertNull(blocker(app, shield, ball, x = 400))
        assertEquals(setOf(calc), TouchTarget.front(listOf(app, shield, ball), own, false))
        // 别的无障碍服务画的浮层照样挡住
        assertEquals("other.reader", blocker(app, Pane(TouchTarget.OVERLAY, "other.reader", 20)))
    }

    @Test fun barsKeyboardAndUnknownWindows() {
        assertNull(blocker(app, Pane(TouchTarget.SYSTEM, "com.android.systemui", 30)))
        assertNull(blocker(app, Pane(2, "com.some.keyboard", 30)))
        val unknown = Pane(TouchTarget.SYSTEM, null, 30)
        assertEquals("", blocker(app, unknown)); assertEquals("", blocker(app, unknown, strict = true))
        // 只有外框时可能误判，没有禁令就不拦
        assertNull(blocker(app, unknown.copy(exact = false))); assertEquals("", blocker(app, unknown.copy(exact = false), strict = true))
        // 有清单，但没有任何窗口接住这一点；完全没有清单时由前台核对兜底
        assertEquals("", blocker(app.copy(holds = box(0, 0, 50, 50)))); assertNull(TouchTarget.blocker(emptyList(), 1, 1, own, true, only))
        assertEquals(setOf(calc), TouchTarget.front(listOf(app, unknown), own, false))
        assertNull(TouchTarget.front(listOf(app, Pane(TouchTarget.APP, null, 2)), own, false))
    }

    @Test fun ownPagesCountOnlyWhenReallyOpen() {
        val mine = Pane(TouchTarget.APP, own, 5)
        assertEquals(setOf(calc), TouchTarget.front(listOf(app, mine), own, false))
        assertEquals(setOf(calc, own), TouchTarget.front(listOf(app, mine), own, true))
    }
}
