package app.fds.plugin

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

/** 画面位移：画一个连续的世界，按已知的位移各拍一张，看认得准不准。 */
class VisionMotionTest {
    private val seeds = java.util.Random(5).let { r -> List(900) { doubleArrayOf(r.nextDouble() * 1400 - 400, r.nextDouble() * 2000 - 400, 6 + r.nextDouble() * 26, r.nextDouble() * 170 + 40, r.nextDouble()) } }
    /** 许多深浅不同的方块和圆，边缘柔一点。位移可以是小数。 */
    private fun world(w: Int, h: Int, sx: Double, sy: Double, scale: Float = 1f, noise: Int = 0, seed: Long = 1): Frame { val v = DoubleArray(w * h) { 90 + 20 * sin((it % w - sx) / 60) }
        for (s in seeds) { val cx = s[0] + sx; val cy = s[1] + sy; val r = s[2]; for (y in maxOf(0, (cy - r - 2).toInt())..minOf(h - 1, (cy + r + 2).toInt())) for (x in maxOf(0, (cx - r - 2).toInt())..minOf(w - 1, (cx + r + 2).toInt())) {
            val d = if (s[4] < .5) maxOf(abs(x - cx), abs(y - cy)) else Math.hypot(x - cx, y - cy); val a = (r - d + .5).coerceIn(0.0, 1.0); v[y * w + x] = v[y * w + x] * (1 - a) + s[3] * a } }
        val n = java.util.Random(seed); return Frame(w, h, IntArray(w * h) { val g = (v[it] + if (noise > 0) n.nextInt(noise * 2 + 1) - noise else 0).toInt().coerceIn(0, 255); g or (g shl 8) or (g shl 16) or (255 shl 24) }, scale) }
    private fun paint(f: Frame, l: Int, t: Int, r: Int, b: Int, seed: Long) { val n = java.util.Random(seed); for (y in t until b step 4) for (x in l until r step 4) { val g = n.nextInt(256); for (j in y until minOf(y + 4, b)) for (i in x until minOf(x + 4, r)) f.px[j * f.w + i] = g * 0x10101 or (255 shl 24) } }
    private fun go(a: Frame, b: Frame, area: Frame.Area? = null, skip: List<Frame.Area> = emptyList()) = VisionMotion.find(a, b, area, skip) { false }

    @Test fun exactToAFractionOfAPixel() {
        val a = world(540, 1200, 0.0, 0.0, noise = 3); var worst = 0.0; go(a, a)
        for ((x, y) in listOf(0.0 to 0.0, 1.0 to 0.0, 7.0 to -3.0, 0.4 to 0.7, 23.3 to 11.6, -90.0 to 45.5, 160.25 to -200.75, 0.0 to 400.0)) { val b = world(540, 1200, x, y, noise = 3, seed = 9); val at = System.nanoTime(); val r = go(a, b).moves; val ms = (System.nanoTime() - at) / 1e6
            assertTrue("$x $y 没认出来", r.isNotEmpty()); val e = maxOf(abs(r[0].dx - x), abs(r[0].dy - y)); worst = maxOf(worst, e); println("MOTION $x,$y -> %.2f,%.2f share %.2f votes %d %.0f ms".format(r[0].dx, r[0].dy, r[0].share, r[0].votes, ms)); assertTrue("$x $y 差 $e", e < .25); assertTrue(r[0].share > .6) }
        println("MOTION worst $worst")
    }

    @Test fun aFixedInterfaceDoesNotPullItBack() {
        val a = world(540, 960, 0.0, 0.0); val b = world(540, 960, 31.0, -12.0); for (f in listOf(a, b)) { paint(f, 0, 0, 540, 220, 3); paint(f, 400, 700, 540, 960, 4) }; paint(a, 100, 400, 180, 480, 7); paint(b, 60, 430, 140, 510, 7)
        val r = go(a, b).moves; assertEquals(31.0, r[0].dx, .25); assertEquals(-12.0, r[0].dy, .25); assertTrue("不动的那一堆也说出来", r.drop(1).any { abs(it.dx) < .1 && abs(it.dy) < .1 })
        val s = go(a, b, skip = listOf(Frame.Area(0, 0, 540, 220), Frame.Area(400, 700, 540, 960))).moves; assertEquals(31.0, s[0].dx, .25); assertTrue(s[0].share > r[0].share); assertTrue(s.none { abs(it.dx) < .1 && abs(it.dy) < .1 })
        val c = go(a, b, Frame.Area(0, 240, 390, 960)).moves[0]; assertEquals(31.0, c.dx, .25); assertEquals(-12.0, c.dy, .25)
    }

    @Test fun answersInScreenPixelsAndSaysWhenItCannotTell() {
        val r = go(world(400, 600, 0.0, 0.0, 2.5f), world(400, 600, 10.0, 4.0, 2.5f)).moves[0]; assertEquals(25.0, r.dx, .5); assertEquals(10.0, r.dy, .5)
        val flat = Frame(300, 300, IntArray(90_000) { -1 }); assertTrue(go(flat, flat).moves.isEmpty()); assertEquals(0, go(flat, flat).blocks)
        // 只有横条纹：左右挪了多少看不出来，不能乱猜
        val bars = Frame(300, 300, IntArray(90_000) { if (floor(it / 300 / 10.0).toInt() % 2 == 0) -1 else 255 shl 24 }); assertTrue(go(bars, bars).moves.isEmpty())
        val x = Frame(300, 300, IntArray(90_000)).also { paint(it, 0, 0, 300, 300, 1) }; val y = Frame(300, 300, IntArray(90_000)).also { paint(it, 0, 0, 300, 300, 2) }; assertTrue("两张不相干的图", go(x, y).moves.none { it.share >= .3 })
        for (k in listOf({ go(flat, Frame(300, 300, IntArray(90_000), 2f)) }, { go(flat, flat, Frame.Area(0, 0, 20, 20)) })) assertEquals("ARG", (runCatching { k() }.exceptionOrNull() as VisionError).code)
    }
}
