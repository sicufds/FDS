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
}
