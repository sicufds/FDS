package app.fds.plugin

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 两帧之间画面整体挪了多少。先用傅里叶变换在缩小的图上找出几个可能的位移，再让许多有花纹的小块各自在原图上对准、投票。
 * 不动的界面和自己在动的东西只占少数票，不会带偏结果。只认平移，不认放大和旋转。
 */
internal object VisionMotion {
    /** 屏幕像素。share：有多少小块同意，0 到 1。 */
    class Move(val dx: Double, val dy: Double, val share: Double, val votes: Int)
    class Result(val moves: List<Move>, val blocks: Int)
    private const val LONG = 256; private const val PATCH = 8; private const val BLOCKS = 320

    fun find(a: Frame, b: Frame, area: Frame.Area?, skip: List<Frame.Area>, stopped: () -> Boolean): Result {
        if (abs(a.scale - b.scale) > 1e-3f) VisionBatch.arg("两张图缩小的倍数不一样，看屏幕时用同样的 scale")
        val k = a.scale; fun lim(v: Int, none: Int) = area?.let { v } ?: none
        val l = maxOf(a.ox, b.ox, lim(area?.left ?: 0, Int.MIN_VALUE)); val t = maxOf(a.oy, b.oy, lim(area?.top ?: 0, Int.MIN_VALUE)); val r = minOf(a.ox + a.width, b.ox + b.width, lim(area?.right ?: 0, Int.MAX_VALUE)); val d = minOf(a.oy + a.height, b.oy + b.height, lim(area?.bottom ?: 0, Int.MAX_VALUE))
        val w = ((r - l) / k).toInt(); val h = ((d - t) / k).toInt(); if (w < 48 || h < 48) VisionBatch.arg("要比的地方太小，长宽至少 ${(48 * k).toInt()} 个像素，而且两张图里都要有")
        val x = grey(a, l, t, w, h); val y = grey(b, l, t, w, h); val mask = BooleanArray(w * h); for (s in skip) for (j in ((s.top - t) / k).toInt().coerceIn(0, h) until ((s.bottom - t) / k).toInt().coerceIn(0, h)) mask.fill(true, j * w + ((s.left - l) / k).toInt().coerceIn(0, w), j * w + ((s.right - l) / k).toInt().coerceIn(0, w))
        val s = max(1, (max(w, h) + LONG - 1) / LONG); val cw = w / s; val ch = h / s; val p = small(x, w, cw, ch, s); val q = small(y, w, cw, ch, s); val out = BooleanArray(cw * ch) { mask[(it / cw * s + s / 2) * w + it % cw * s + s / 2] }
        if (stopped()) throw VisionError("CANCELLED", "已停止")
        val spots = spots(p, out, cw, ch); val guess = peaks(p, q, out, cw, ch); if (stopped()) throw VisionError("CANCELLED", "已停止")
        val votes = ArrayList<DoubleArray>(); var asked = 0
        for (c in spots) { val cx = c % cw; val cy = c / cw; var best = Float.MAX_VALUE; var bx = 0; var by = 0; var seen = false
            for ((gx, gy) in guess) for (ey in -1..1) for (ex in -1..1) { val mx = gx + ex; val my = gy + ey; val e = far(p, q, cw, ch, cx, cy, mx, my, best); if (e < Float.MAX_VALUE) seen = true; if (e < best) { best = e; bx = mx; by = my } }
            // 挪出画面的小块不算数
            if (!seen) continue; val o = corner(x, mask, w, h, cx * s + s / 2, cy * s + s / 2, PATCH / 2 * s); if (o < 0) continue
            val v = sharpen(x, y, mask, w, h, o % w, o / w, bx * s, by * s, s + 1) ?: continue; asked++; if (!v[2].isNaN()) votes.add(v) }
        return Result(count(votes, asked).map { Move(it.dx * k, it.dy * k, it.share, it.votes) }, asked)
    }

    private fun grey(f: Frame, l: Int, t: Int, w: Int, h: Int): FloatArray { val x0 = ((l - f.ox) / f.scale).roundToInt().coerceIn(0, f.w - w); val y0 = ((t - f.oy) / f.scale).roundToInt().coerceIn(0, f.h - h)
        return FloatArray(w * h).also { o -> for (j in 0 until h) { var i = (y0 + j) * f.w + x0; val e = j * w; for (n in e until e + w) { val c = f.px[i++]; o[n] = .299f * (c and 255) + .587f * (c shr 8 and 255) + .114f * (c shr 16 and 255) } } } }
    private fun small(a: FloatArray, w: Int, cw: Int, ch: Int, s: Int): FloatArray = if (s == 1) a.copyOf(cw * ch).also { if (w != cw) for (y in 0 until ch) a.copyInto(it, y * cw, y * w, y * w + cw) } else FloatArray(cw * ch).also { o -> val one = 1f / (s * s)
        for (y in 0 until ch) for (j in 0 until s) { var i = (y * s + j) * w; for (x in y * cw until y * cw + cw) { var v = 0f; for (n in 0 until s) v += a[i++]; o[x] += v * one } } }

    /** 横竖都有花纹的小块：只有一个方向的边，沿着边挪了多少是看不出来的。分散着取。 */
    private fun spots(a: FloatArray, out: BooleanArray, w: Int, h: Int): List<Int> {
        val step = max(4, sqrt((w * h).toDouble() / BLOCKS).toInt()); val got = ArrayList<Int>(); val half = PATCH / 2
        for (y0 in half + 1 until h - half - 1 step step) for (x0 in half + 1 until w - half - 1 step step) { var best = 0f; var at = -1
            for (cy in y0 until min(y0 + step, h - half - 1) step 3) for (cx in x0 until min(x0 + step, w - half - 1) step 3) { if (out[cy * w + cx]) continue; var xx = 0f; var yy = 0f; var xy = 0f
                for (y in cy - half until cy + half) for (x in cx - half until cx + half) { val i = y * w + x; val gx = a[i + 1] - a[i - 1]; val gy = a[i + w] - a[i - w]; xx += gx * gx; yy += gy * gy; xy += gx * gy }
                val low = (xx + yy) / 2 - sqrt((xx - yy) * (xx - yy) / 4 + xy * xy); if (low > best) { best = low; at = cy * w + cx } }
            // 平均每点要有几级亮度的变化，不然是噪点
            if (at >= 0 && best > 9f * PATCH * PATCH) got.add(at) }
        // 每一格最多出一个，不按花纹强弱挑：花哨的界面不能靠这个多占票
        return got
    }

    /** 缩小图上的一小块，在原图里哪一点的花纹最明显。没有返回 -1。 */
    private fun corner(a: FloatArray, mask: BooleanArray, w: Int, h: Int, cx: Int, cy: Int, reach: Int): Int { var best = 0f; var at = -1; val step = max(2, reach / 3)
        for (oy in -reach..reach step step) for (ox in -reach..reach step step) { val x0 = cx + ox; val y0 = cy + oy; if (x0 < 9 || y0 < 9 || x0 > w - 9 || y0 > h - 9 || mask[y0 * w + x0]) continue; var xx = 0f; var yy = 0f; var xy = 0f
            for (y in y0 - 7..y0 + 6 step 2) for (x in x0 - 7..x0 + 6 step 2) { val i = y * w + x; val gx = a[i + 1] - a[i - 1]; val gy = a[i + w] - a[i - w]; xx += gx * gx; yy += gy * gy; xy += gx * gy }
            val low = (xx + yy) / 2 - sqrt((xx - yy) * (xx - yy) / 4 + xy * xy); if (low > best) { best = low; at = y0 * w + x0 } }
        return if (best > 100f * 49) at else -1 }

    private fun far(a: FloatArray, b: FloatArray, w: Int, h: Int, cx: Int, cy: Int, dx: Int, dy: Int, stop: Float): Float { val m = PATCH / 2; if (cx + dx - m < 0 || cy + dy - m < 0 || cx + dx + m > w || cy + dy + m > h) return Float.MAX_VALUE
        var e = 0f; for (y in cy - m until cy + m) { var i = y * w + cx - m; var j = (y + dy) * w + cx + dx - m; for (n in 0 until PATCH) e += abs(a[i++] - b[j++]); if (e >= stop) return min(e, 1e30f) }; return e }

    /** 在原图上对准到零点几个像素。返回空：挪出去了，不算；第三个数不是数：对不上，算一张反对票。 */
    private fun sharpen(a: FloatArray, b: FloatArray, mask: BooleanArray, w: Int, h: Int, cx: Int, cy: Int, dx: Int, dy: Int, near: Int): DoubleArray? {
        val m = 8; if (cx - m < 0 || cy - m < 0 || cx + m > w || cy + m > h || mask[cy * w + cx]) return null; val x = cx + dx; val y = cy + dy
        if (x - m - near < 0 || y - m - near < 0 || x + m + near > w || y + m + near > h || mask[y * w + x]) return null
        val n = near * 2 + 1; val e = FloatArray(n * n); var best = 0
        for (j in 0 until n) for (i in 0 until n) { var v = 0f; for (r in -m until m) { var p = (cy + r) * w + cx - m; var q = (y + r + j - near) * w + x - m + i - near; for (c in 0 until 2 * m) { val d = a[p++] - b[q++]; v += d * d } }; e[j * n + i] = v; if (v < e[best]) best = j * n + i }
        var mean = 0f; for (r in -m until m) for (c in -m until m) mean += a[(cy + r) * w + cx + c]; mean /= 4 * m * m; var own = 0f; for (r in -m until m) for (c in -m until m) { val d = a[(cy + r) * w + cx + c] - mean; own += d * d }
        val i = best % n; val j = best / n; val bad = doubleArrayOf(0.0, 0.0, Double.NaN); if (i == 0 || j == 0 || i == n - 1 || j == n - 1 || e[best] > .35f * own + 4f * 4 * m * m) return bad
        fun part(l: Float, c: Float, r: Float): Double { val u = l - 2 * c + r; return if (u <= 0f) 0.0 else ((l - r) / (2 * u)).toDouble().coerceIn(-.5, .5) }
        return doubleArrayOf(dx + i - near + part(e[best - 1], e[best], e[best + 1]), dy + j - near + part(e[best - n], e[best], e[best + n]), 0.0)
    }

    /** 票最多的一堆算结果，剩下的再数一次，最多三堆。 */
    private fun count(all: List<DoubleArray>, asked: Int): List<Move> { val left = all.toMutableList(); val got = ArrayList<Move>()
        while (got.size < 3) { val c = left.maxByOrNull { o -> left.count { near(o, it[0], it[1], 1.0) } } ?: break; var g = left.filter { near(c, it[0], it[1], 1.0) }; var x = mid(g, 0); var y = mid(g, 1)
            g = left.filter { near(it, x, y, 1.0) }; if (g.size < max(5, asked / 10)) break; val fine = g.filter { near(it, x, y, .5) }.ifEmpty { g }; x = fine.sumOf { it[0] } / fine.size; y = fine.sumOf { it[1] } / fine.size
            got.add(Move(x, y, g.size.toDouble() / asked, g.size)); left.removeAll(g.toSet()) }
        return got }
    private fun near(a: DoubleArray, x: Double, y: Double, r: Double) = abs(a[0] - x) <= r && abs(a[1] - y) <= r
    private fun mid(l: List<DoubleArray>, i: Int) = l.map { it[i] }.sorted()[l.size / 2]

    // ---- 相位相关：猜出几个可能的位移 ----

    private fun up(v: Int): Int { var n = 32; while (n < v) n *= 2; return n }
    private fun peaks(a: FloatArray, b: FloatArray, out: BooleanArray, cw: Int, ch: Int): List<Pair<Int, Int>> {
        val w = up(cw); val h = up(ch); val re = FloatArray(w * h); val im = FloatArray(w * h); fun mean(p: FloatArray): Float { var s = 0f; for (v in p) s += v; return s / p.size }; val ma = mean(a); val mb = mean(b)
        // 两张实数图放进一次变换里算。边上压低，免得画面的边框自己跟自己对上
        val wx = FloatArray(cw) { (.5 - .5 * cos(2 * PI * (it + .5) / cw)).toFloat() }; val wy = FloatArray(ch) { (.5 - .5 * cos(2 * PI * (it + .5) / ch)).toFloat() }
        for (y in 0 until ch) for (x in 0 until cw) { val i = y * cw + x; if (out[i]) continue; val v = wx[x] * wy[y]; re[y * w + x] = (a[i] - ma) * v; im[y * w + x] = (b[i] - mb) * v }
        fft2(re, im, w, h); val xr = FloatArray(w * h); val xi = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) { val i = y * w + x; val j = (h - y) % h * w + (w - x) % w; val ar = (re[i] + re[j]) / 2; val ai = (im[i] - im[j]) / 2; val br = (im[i] + im[j]) / 2; val bi = (re[j] - re[i]) / 2
            // conj(B)·A，再取共轭的反变换，等于位移处的尖峰
            val r = ar * br + ai * bi; val c = ar * bi - ai * br; val z = sqrt(r * r + c * c) + 1e-3f; xr[i] = r / z; xi[i] = -c / z }
        fft2(xr, xi, w, h); val got = arrayListOf(0 to 0); val v = xr
        repeat(8) { var m = 0; for (i in v.indices) if (v[i] > v[m]) m = i; val x = m % w; val y = m / w; got.add((if (x > w / 2) x - w else x) to (if (y > h / 2) y - h else y)); for (j in -2..2) for (i in -2..2) v[(y + j + h) % h * w + (x + i + w) % w] = -Float.MAX_VALUE }
        return got.distinct()
    }
    private fun fft2(re: FloatArray, im: FloatArray, w: Int, h: Int) { val a = FloatArray(max(w, h)); val b = FloatArray(max(w, h)); val fw = Turn(w); val fh = Turn(h)
        for (y in 0 until h) { re.copyInto(a, 0, y * w, y * w + w); im.copyInto(b, 0, y * w, y * w + w); fw.go(a, b); a.copyInto(re, y * w, 0, w); b.copyInto(im, y * w, 0, w) }
        for (x in 0 until w) { for (y in 0 until h) { a[y] = re[y * w + x]; b[y] = im[y * w + x] }; fh.go(a, b); for (y in 0 until h) { re[y * w + x] = a[y]; im[y * w + x] = b[y] } } }
    private class Turn(val n: Int) { val c = FloatArray(n / 2) { cos(2 * PI * it / n).toFloat() }; val s = FloatArray(n / 2) { -sin(2 * PI * it / n).toFloat() }
        fun go(re: FloatArray, im: FloatArray) { var j = 0
            for (i in 1 until n) { var bit = n shr 1; while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }; j = j or bit; if (i < j) { val r = re[i]; re[i] = re[j]; re[j] = r; val m = im[i]; im[i] = im[j]; im[j] = m } }
            var len = 2; while (len <= n) { val half = len / 2; val step = n / len; for (i in 0 until n step len) for (k in 0 until half) { val cr = c[k * step]; val ci = s[k * step]; val p = i + k; val q = p + half; val r = re[q] * cr - im[q] * ci; val m = re[q] * ci + im[q] * cr; re[q] = re[p] - r; im[q] = im[p] - m; re[p] += r; im[p] += m }; len *= 2 } } }
}
