package app.fds.plugin

import app.fds.tools.screen.Strokes
import app.fds.tools.screen.Strokes.P
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StrokesTest {
    private fun joined(from: List<P>, frames: List<List<P>>, ms: Int) = Strokes.plan(from, frames, ms).also { l ->
        assertEquals(ms, l.sumOf { it.ms }); assertTrue(l.all { it.ms <= Strokes.PIECE })
        // 系统只认起点等于上一段终点的
        for (f in from.indices) { assertEquals(from[f], l.first().paths[f].first()); assertEquals(frames.last()[f], l.last().paths[f].last()); l.zipWithNext { a, b -> assertEquals(a.paths[f].last(), b.paths[f].first()) } }
    }
    @Test fun aShortMoveIsOnePiece() { val l = joined(listOf(P(10, 10)), listOf(listOf(P(50, 30))), 25); assertEquals(listOf(P(10, 10), P(50, 30)), l.single().paths.single()) }
    @Test fun aLongMoveIsCutSoItCanStopQuickly() { val l = joined(listOf(P(0, 0)), listOf(listOf(P(1000, 0))), 1000); assertEquals(listOf(200, 400, 600, 800, 1000), l.map { it.paths[0].last().x }) }
    @Test fun aRouteKeepsItsCornersAndSpeed() {
        val l = joined(listOf(P(0, 0)), listOf(listOf(P(300, 0)), listOf(P(300, 100))), 400)
        assertEquals(listOf(P(0, 0), P(200, 0)), l[0].paths[0]); assertEquals(listOf(P(200, 0), P(300, 0), P(300, 100)), l[1].paths[0])
    }
    @Test fun stayingAndSeveralFingers() {
        assertEquals(listOf(P(5, 5)), joined(listOf(P(5, 5)), listOf(listOf(P(5, 5))), 100).single().paths.single())
        val two = joined(listOf(P(0, 0), P(100, 100)), listOf(listOf(P(0, 50), P(100, 300))), 300); assertEquals(2, two.size); assertEquals(listOf(P(0, 25), P(100, 200)), two[0].paths.map { it.last() })
    }

    @Test fun aGlideKeepsEachStopAtItsOwnMoment() {
        val r = Strokes.Route(listOf(P(0, 0), P(100, 0), P(100, 240)), intArrayOf(0, 20, 260)); assertEquals(260, r.ms); assertEquals(P(100, 240), r.end)
        assertEquals(P(50, 0), r.spot(10.0)); assertEquals(P(100, 0), r.spot(20.0)); assertEquals(P(100, 120), r.spot(140.0)); assertEquals(P(100, 240), r.spot(999.0))
        // 一小段跨过拐角时，拐角不会被抄近路；晚到的一段把错过的拐角补上
        assertEquals(listOf(P(0, 0), P(100, 0), P(100, 4)), r.leg(P(0, 0), 0.0, 24.0)); assertEquals(listOf(P(30, 0), P(100, 0), P(100, 180)), r.leg(P(30, 0), 6.0, 200.0))
        // 停在原地的一段只有一个点；换路线时从手指现在的地方走，不跳回起点
        assertEquals(listOf(P(100, 240)), r.leg(P(100, 240), 260.0, 300.0)); assertEquals(P(7, 9), r.leg(P(7, 9), 0.0, 10.0).first())
        assertEquals(P(50, 0), Strokes.along(listOf(P(0, 0), P(100, 0), P(100, 100)), 0.25)); assertEquals(P(100, 50), Strokes.along(listOf(P(0, 0), P(100, 0), P(100, 100)), 0.75)); assertEquals(P(3, 3), Strokes.along(listOf(P(3, 3)), 0.5))
    }
}
