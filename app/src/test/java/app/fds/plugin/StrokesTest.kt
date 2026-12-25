package app.fds.plugin

import app.fds.tools.screen.Strokes
import app.fds.tools.screen.Strokes.P
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StrokesTest {
    /** 按固定的一小段走完，像真的那样一段接一段。 */
    private fun walked(from: List<P>, frames: List<List<P>>, ms: Int, step: Int): List<List<List<P>>> { val t = Strokes.Track(from, frames, ms); var here = from; var n = 0; val out = ArrayList<List<List<P>>>()
        while (n < ms) { val to = minOf(ms, n + step); val l = t.leg(here, n.toDouble(), to.toDouble()); for (f in from.indices) assertEquals(here[f], l[f].first()); out.add(l); here = l.map { it.last() }; n = to }
        assertEquals(frames.last(), here); return out }
    @Test fun aMoveGoesAtAnEvenSpeed() { assertEquals(listOf(200, 400, 600, 800, 1000), walked(listOf(P(0, 0)), listOf(listOf(P(1000, 0))), 1000, 200).map { it[0].last().x }) }
    @Test fun aRouteKeepsItsCornersAndSpeed() { val l = walked(listOf(P(0, 0)), listOf(listOf(P(300, 0)), listOf(P(300, 100))), 400, 200)
        assertEquals(listOf(P(0, 0), P(200, 0)), l[0][0]); assertEquals(listOf(P(200, 0), P(300, 0), P(300, 100)), l[1][0]) }
    @Test fun stayingAndSeveralFingers() {
        assertEquals(listOf(P(5, 5)), walked(listOf(P(5, 5)), listOf(listOf(P(5, 5))), 100, 100).single().single())
        val two = walked(listOf(P(0, 0), P(100, 100)), listOf(listOf(P(0, 50), P(100, 300))), 300, 150); assertEquals(listOf(P(0, 25), P(100, 200)), two[0].map { it.last() })
    }
    /** 正走着时挪开一点：剩下的路照走，整体偏过去；没有跳变。 */
    @Test fun aSmallCorrectionShiftsWhatIsLeft() {
        val r = Strokes.Route(listOf(P(0, 0), P(100, 0), P(200, 0)), intArrayOf(0, 100, 200)); val (stops, at) = r.shifted(50.0, 0, 40, 20) { it }
        assertEquals(listOf(20, 50, 150), at); assertEquals(listOf(P(70, 40), P(100, 40), P(200, 40)), stops)
        val n = Strokes.Route(listOf(P(50, 0)) + stops, intArrayOf(0) + at); assertEquals(P(60, 20), n.spot(10.0)); assertEquals(P(150, 40), n.spot(100.0))
        // 再挪一次，两次加在一起
        val (more, _) = n.shifted(10.0, 0, -40, 20) { it }; assertEquals(P(200, 0), more.last())
        assertEquals(P(200, 9), r.shifted(50.0, 0, 40, 20) { P(it.x, minOf(9, it.y)) }.first.last())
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

    @Test fun aPartOfAPathKeepsItsCorners() {
        val l = listOf(Strokes.P(0, 0), Strokes.P(100, 0), Strokes.P(100, 100))
        org.junit.Assert.assertEquals(listOf(Strokes.P(50, 0), Strokes.P(100, 0), Strokes.P(100, 50)), Strokes.part(l, 0.25, 0.75))
        org.junit.Assert.assertEquals(listOf(Strokes.P(100, 50), Strokes.P(100, 100)), Strokes.part(l, 0.75, 1.0))
        org.junit.Assert.assertEquals(listOf(Strokes.P(7, 7)), Strokes.part(listOf(Strokes.P(7, 7)), 0.0, 0.5))
    }
}
