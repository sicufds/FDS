package app.fds.plugin

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameTest {
    private class Pad(val w: Int, val h: Int, back: Int = 0x101418) { val px = IntArray(w * h) { back or (255 shl 24) }
        fun box(l: Int, t: Int, r: Int, b: Int, c: Int) { for (y in t until b) for (x in l until r) px[y * w + x] = c or (255 shl 24) }
        fun disc(cx: Int, cy: Int, q: Int, c: Int) { for (y in cy - q..cy + q) for (x in cx - q..cx + q) if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= q * q && x in 0 until w && y in 0 until h) px[y * w + x] = c or (255 shl 24) }
        fun frame(scale: Float = 1f, ox: Int = 0, oy: Int = 0) = Frame(w, h, IntArray(px.size) { Frame.flip(px[it]) or (255 shl 24) }, scale, ox, oy) }

    @Test fun colourAtAPointUsesScreenCoordinates() {
        val p = Pad(50, 100); p.box(10, 20, 20, 30, 0xFF3B30); val f = p.frame(2f)
        assertEquals(0xFF3B30, f.color(30, 50)); assertEquals(0x101418, f.color(0, 0)); assertEquals(-1, f.color(100, 0)); assertEquals(-1, f.color(-1, 5))
        // 只共享一个小窗口时，画面从窗口的位置算起
        val g = p.frame(2f, 300, 400); assertEquals(0xFF3B30, g.color(330, 450)); assertEquals(-1, g.color(299, 450)); assertEquals(listOf(320, 440, 340, 460), g.find(0xFF3B30, 5)[0].let { listOf(it.left, it.top, it.right, it.bottom) })
        assertEquals(listOf(330), g.find(0xFF3B30, 5, Frame.Area(300, 400, 400, 600)).map { it.x }); assertTrue(g.find(0xFF3B30, 5, Frame.Area(0, 0, 300, 400)).isEmpty())
    }

    @Test fun blobsAreFoundWholeAndInOrder() {
        val p = Pad(200, 200); p.disc(50, 50, 20, 0xE02020); p.disc(150, 120, 10, 0xF03030); p.box(5, 190, 6, 191, 0xE02020)
        val l = p.frame().find(0xE82828, 12); assertEquals(2, l.size)
        assertEquals(50, l[0].x); assertEquals(50, l[0].y); assertEquals(150, l[1].x); assertEquals(120, l[1].y); assertTrue(l[0].size in 1200..1300)
        // 只看一块区域
        assertEquals(listOf(150), p.frame().find(0xE82828, 12, Frame.Area(100, 0, 200, 200)).map { it.x }); assertTrue(p.frame().find(0x00FF00, 12).isEmpty())
        // 缩小的画面，报的仍是屏幕坐标
        p.frame(2f).find(0xE82828, 12)[0].let { assertEquals(101, it.x); assertEquals(60, it.left); assertTrue(it.size in 4800..5200) }
    }

    @Test fun oddShapesAreOneBlobEach() {
        // U 形、螺旋、斜线：中途才连上的也算一块
        val p = Pad(120, 60); p.box(5, 5, 10, 50, 0xFFFFFF); p.box(30, 5, 35, 50, 0xFFFFFF); p.box(5, 45, 35, 50, 0xFFFFFF)
        for (i in 0 until 30) p.box(60 + i, 10 + i, 61 + i, 11 + i, 0xFFFFFF)
        val l = p.frame().find(0xFFFFFF, 0); assertEquals(2, l.size); assertEquals(listOf(5, 5, 35, 50), l[0].let { listOf(it.left, it.top, it.right, it.bottom) }); assertEquals(30, l[1].size)
    }

    /** 随机画面，和最笨但一定对的逐点扩散比，结果必须一样。 */
    @Test fun agreesWithTheSlowObviousWay() {
        val rnd = Random(7)
        repeat(200) { round ->
            val w = 1 + rnd.nextInt(40); val h = 1 + rnd.nextInt(40); val on = BooleanArray(w * h) { rnd.nextInt(100) < 20 + round % 60 }
            val f = Frame(w, h, IntArray(w * h) { if (on[it]) 0xFFFFFF else 0 }); val left = on.copyOf(); val want = ArrayList<List<Int>>()
            for (s in left.indices) if (left[s]) { val q = ArrayDeque(listOf(s)); left[s] = false; var l = w; var t = h; var r = 0; var b = 0; var n = 0
                while (q.isNotEmpty()) { val i = q.removeFirst(); val x = i % w; val y = i / w; n++; l = minOf(l, x); t = minOf(t, y); r = maxOf(r, x + 1); b = maxOf(b, y + 1)
                    for (dy in -1..1) for (dx in -1..1) { val a = x + dx; val c = y + dy; if (a in 0 until w && c in 0 until h && left[c * w + a]) { left[c * w + a] = false; q.add(c * w + a) } } }
                want.add(listOf(l, t, r, b, n)) }
            val got = f.find(0xFFFFFF, 0, minSize = 1, limit = 100000).map { listOf(it.left, it.top, it.right, it.bottom, it.size) }
            val by = compareBy<List<Int>>({ it[0] }, { it[1] }, { it[2] }, { it[3] }, { it[4] }); assertEquals("round $round $w x $h", want.sortedWith(by), got.sortedWith(by))
        }
    }

    @Test fun aPictureIsFoundWhereItIs() {
        val rnd = Random(3); val p = Pad(300, 400); for (i in p.px.indices) p.px[i] = (rnd.nextInt(60) shl 16) or (rnd.nextInt(60) shl 8) or rnd.nextInt(60)
        fun card(x: Int, y: Int, noise: Int) { p.box(x, y, x + 30, y + 44, 0xF5F0E0); p.disc(x + 15, y + 16, 8, 0xC02040); p.box(x + 6, y + 32, x + 24, y + 38, 0x304080)
            for (yy in y until y + 44) for (xx in x until x + 30) { val c = p.px[yy * 300 + xx]
                fun n(s: Int): Int = ((c shr s and 255) + rnd.nextInt(2 * noise + 1) - noise).coerceIn(0, 255) shl s
                p.px[yy * 300 + xx] = n(16) or n(8) or n(0) } }
        card(20, 30, 0); val pic = p.frame().cut(Frame.Area(20, 30, 50, 74)); card(201, 333, 8); card(133, 150, 0); p.box(133, 150, 163, 172, 0x00A000)
        val l = p.frame().match(pic, 0.93f); assertEquals(l.map { "${it.left},${it.top} ${it.score}" }.toString(), listOf(20 to 30, 201 to 333), l.map { it.left to it.top }); assertEquals(1f, l[0].score, 0.0001f); assertTrue(l[1].score > 0.95f)
        assertEquals(listOf(201), p.frame().match(pic, 0.93f, Frame.Area(100, 200, 300, 400)).map { it.left })
    }

    @Test fun rawPixelsAreRedGreenBlueAlpha() {
        val p = Pad(4, 2, 0); p.box(0, 0, 2, 2, 0x204060); p.box(2, 0, 4, 2, 0xFF0000); val f = p.frame(2f)
        fun b(vararg v: Int) = v.map { it.toByte() }
        assertEquals(b(0x20, 0x40, 0x60, 255, 255, 0, 0, 255), f.pixels(null, 2, 1).toList())
        assertEquals(b(255, 0, 0, 255), f.pixels(Frame.Area(4, 0, 8, 4), 1, 1).toList()); assertEquals(2 * 2 * 4, f.pixels(Frame.Area(4, 0, 8, 4), 2, 2).size)
        assertEquals(b(0x8F, 0x20, 0x30, 255), f.pixels(null, 1, 1).toList()); assertEquals(6 * 6 * 4, f.pixels(null, 6, 6).size)
    }

    @Test fun aSavedPictureFitsASmallerView() {
        val big = Pad(200, 200); big.disc(100, 100, 30, 0x30C060); val pic = big.frame(1f).cut(Frame.Area(60, 60, 140, 140)); val small = Pad(100, 100); small.disc(50, 50, 15, 0x30C060)
        val fit = pic.like(small.frame(2f))!!; assertEquals(40, fit.w); assertEquals(2f, fit.scale); assertEquals(1, small.frame(2f).match(fit, 0.9f).size); assertNull(small.frame(2f).like(big.frame(1f)))
    }

    @Test fun movementIsNoticed() {
        val a = Pad(90, 90); val b = Pad(90, 90); b.box(0, 0, 45, 90, 0xFFFFFF)
        assertEquals(0f, a.frame().changed(a.frame()), 0f); assertEquals(0.5f, b.frame().changed(a.frame()), 0.02f); assertEquals(0f, b.frame().changed(a.frame(), Frame.Area(45, 0, 90, 90)), 0f)
    }

    @Test fun fastEnoughForEveryFrame() {
        val rnd = Random(5); val p = Pad(540, 1200); for (i in 0 until 60) p.disc(rnd.nextInt(540), rnd.nextInt(1200), 4 + rnd.nextInt(20), if (i % 2 == 0) 0xE02020 else 0x20A0E0)
        val f = p.frame(2f); val pic = f.cut(Frame.Area(200, 200, 280, 300))
        fun ms(n: Int, go: () -> Unit): Double { repeat(30) { go() }; val t = System.nanoTime(); repeat(n) { go() }; return (System.nanoTime() - t) / 1e6 / n }
        val q = Pad(540, 1200); for (y in 0 until 1200 step 5) for (x in 0 until 540 step 5) q.box(x, y, x + 5, y + 5, rnd.nextInt(0xFFFFFF)); val noisy = q.frame(2f); val part = noisy.cut(Frame.Area(302, 906, 382, 1006)); assertEquals(listOf(302 to 906), noisy.match(part).map { it.left to it.top })
        println("SPEED noisy ${ms(20) { noisy.match(part) }} ms, disc ${f.find(0xE02020, 20)[0].let { d -> val u = f.cut(Frame.Area(d.left - 10, d.top - 10, d.right + 10, d.bottom + 10)); "${f.match(u, 0.95f).size} hits " + ms(20) { f.match(u, 0.95f) } }} ms")
        println("SPEED find ${ms(100) { f.find(0xE02020, 20) }} ms, match ${ms(20) { f.match(pic, 0.9f) }} ms, changed ${ms(100) { f.changed(f) }} ms")
    }
}
