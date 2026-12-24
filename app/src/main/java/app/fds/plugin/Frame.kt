package app.fds.plugin

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 一张图：屏幕的一帧，或剪下来、从文件读出来的图片。只在内存里，不落文件。
 * 画面通常比屏幕小（scale 倍），省时间；对外的坐标一律是屏幕坐标，插件不用自己换算。
 * px：每点一个数，从低位到高位是红、绿、蓝、透明，和系统给的内存顺序一样，不用逐点换。
 * ox、oy：图的左上角在屏幕上的位置。剪下来的图从 0,0 算起。
 */
internal class Frame(val w: Int, val h: Int, val px: IntArray, val scale: Float = 1f, val ox: Int = 0, val oy: Int = 0) {
    init { require(w > 0 && h > 0 && px.size >= w * h) }
    val width: Int get() = (w * scale).toInt()
    val height: Int get() = (h * scale).toInt()

    /** 屏幕坐标的一块区域，右边和下边不含在内。 */
    class Area(val left: Int, val top: Int, val right: Int, val bottom: Int)
    /** 找到的一处。x、y 是中心，size 是大约占多少个屏幕像素，score 只有按图片找时才有，1 = 完全一样。 */
    class Hit(val x: Int, val y: Int, val left: Int, val top: Int, val right: Int, val bottom: Int, val size: Int, val score: Float = 1f)

    private fun inX(v: Int) = ((v - ox) / scale).toInt().coerceIn(0, w)
    private fun inY(v: Int) = ((v - oy) / scale).toInt().coerceIn(0, h)
    private fun outX(v: Int) = ox + (v * scale).toInt()
    private fun outY(v: Int) = oy + (v * scale).toInt()

    /** 某一点的颜色，0xRRGGBB。图外返回 -1。 */
    fun color(x: Int, y: Int): Int { val a = ((x - ox) / scale).toInt(); val b = ((y - oy) / scale).toInt(); return if (x < ox || y < oy || a >= w || b >= h) -1 else flip(px[b * w + a]) }

    /**
     * 找颜色接近 rgb 的色块。near：红绿蓝每一项最多差多少。minSize：小于这么多屏幕像素的不要，用来去掉杂点。
     * 相连的（含斜着相连）算一块，从大到小排。
     */
    fun find(rgb: Int, near: Int, area: Area? = null, minSize: Int = 16, limit: Int = 100): List<Hit> {
        val want = flip(rgb); val r = want shr 16 and 255; val g = want shr 8 and 255; val b = want and 255
        val x0 = area?.let { inX(it.left) } ?: 0; val y0 = area?.let { inY(it.top) } ?: 0; val x1 = area?.let { inX(it.right) } ?: w; val y1 = area?.let { inY(it.bottom) } ?: h
        if (x0 >= x1 || y0 >= y1) return emptyList()
        // 每行切成一段一段，和上一行挨着的并成一块：比逐点扩散快，也不会因为块太大而栈溢出
        var n = 0; var up = IntArray(512); var box = IntArray(512 * 5)
        fun root(i: Int): Int { var a = i; while (up[a] != a) { up[a] = up[up[a]]; a = up[a] }; return a }
        val width = x1 - x0; var prev = IntArray(width / 2 * 3 + 6); var prevN = 0; var cur = IntArray(prev.size); var curN = 0
        for (y in y0 until y1) {
            curN = 0; var x = x0; val row = y * w; var p = 0
            while (x < x1) {
                var c = px[row + x]
                if (abs((c shr 16 and 255) - r) > near || abs((c shr 8 and 255) - g) > near || abs((c and 255) - b) > near) { x++; continue }
                val s = x
                do { x++; if (x >= x1) break; c = px[row + x] } while (abs((c shr 16 and 255) - r) <= near && abs((c shr 8 and 255) - g) <= near && abs((c and 255) - b) <= near)
                var id = -1
                while (p < prevN && prev[p + 1] < s) p += 3
                var q = p
                while (q < prevN && prev[q] <= x) { val o = root(prev[q + 2]); if (id < 0) id = o else if (o != id) { val k = min(o, id); val d = max(o, id); up[d] = k; id = k
                    val a = k * 5; val e = d * 5; box[a] = min(box[a], box[e]); box[a + 1] = min(box[a + 1], box[e + 1]); box[a + 2] = max(box[a + 2], box[e + 2]); box[a + 3] = max(box[a + 3], box[e + 3]); box[a + 4] += box[e + 4] }
                    q += 3 }
                if (id < 0) { if (n == up.size) { up = up.copyOf(n * 2); box = box.copyOf(n * 10) }; id = n++; up[id] = id; val a = id * 5; box[a] = s; box[a + 1] = y; box[a + 2] = x; box[a + 3] = y + 1; box[a + 4] = 0 }
                val a = id * 5; box[a] = min(box[a], s); box[a + 2] = max(box[a + 2], x); box[a + 3] = y + 1; box[a + 4] += x - s
                cur[curN] = s; cur[curN + 1] = x; cur[curN + 2] = id; curN += 3
            }
            val t = prev; prev = cur; cur = t; prevN = curN
        }
        val one = scale * scale; val got = ArrayList<Hit>()
        for (i in 0 until n) if (up[i] == i) { val a = i * 5; val size = (box[a + 4] * one).toInt(); if (size >= minSize) got.add(hit(box[a], box[a + 1], box[a + 2], box[a + 3], size, 1f)) }
        got.sortByDescending { it.size }
        return if (got.size > limit) got.subList(0, limit) else got
    }

    private fun hit(l: Int, t: Int, r: Int, b: Int, size: Int, score: Float) = Hit((outX(l) + outX(r)) / 2, (outY(t) + outY(b)) / 2, outX(l), outY(t), outX(r), outY(b), size, score)

    /** 剪下一块，用来当作要找的图。 */
    fun cut(a: Area): Frame { val l = inX(a.left); val t = inY(a.top); val r = inX(a.right); val b = inY(a.bottom); require(r > l && b > t) { "区域是空的，或者在屏幕外面" }
        val o = IntArray((r - l) * (b - t)); for (y in t until b) px.copyInto(o, (y - t) * (r - l), y * w + l, y * w + r); return Frame(r - l, b - t, o, scale) }

    /**
     * 找和 pic 长得一样的地方。like：最低有多像，1 = 完全一样。pic 要用同样的 scale 剪下来。
     * 先在缩小的画面上粗找，每一处只留最像的，再回到原画面对准。pic 是一片纯色时到处都像，应该改用 [find]。
     */
    fun match(pic: Frame, like: Float = 0.9f, area: Area? = null, limit: Int = 20): List<Hit> {
        val x0 = area?.let { inX(it.left) } ?: 0; val y0 = area?.let { inY(it.top) } ?: 0; val x1 = (area?.let { inX(it.right) } ?: w) - pic.w; val y1 = (area?.let { inY(it.bottom) } ?: h) - pic.h
        if (x0 > x1 || y0 > y1) return emptyList()
        val step = (min(pic.w, pic.h) / 6).coerceIn(1, 4); val big = small(step); val tiny = pic.small(step)
        val cells = tiny.w * tiny.h; val rough = (((1 - like) * 765 * 1.5f + 50) * cells).toInt()
        // 粗找：差多少、在哪里，存成一个数方便排序
        var spots = LongArray(256); var n = 0
        for (y in y0 / step..min(y1 / step, big.h - tiny.h)) for (x in x0 / step..min(x1 / step, big.w - tiny.w)) {
            var d = 0; var yy = 0
            while (yy < tiny.h && d <= rough) { val a = (y + yy) * big.w + x; val b = yy * tiny.w; for (xx in 0 until tiny.w) d += gap(big.px[a + xx], tiny.px[b + xx]); yy++ }
            if (d <= rough) { if (n == spots.size) spots = spots.copyOf(n * 2); spots[n++] = (d.toLong() shl 32) or (y * big.w + x).toLong() }
        }
        spots.sort(0, n)
        val taken = BooleanArray(big.w * big.h); val found = ArrayList<Hit>(); var tried = 0; val rx = max(1, tiny.w / 2); val ry = max(1, tiny.h / 2)
        for (i in 0 until n) {
            val at = (spots[i] and 0xFFFFFFFFL).toInt(); if (taken[at]) continue
            if (++tried > 200) break
            val cx = at % big.w; val cy = at / big.w
            for (yy in max(0, cy - ry + 1) until min(big.h, cy + ry)) java.util.Arrays.fill(taken, yy * big.w + max(0, cx - rx + 1), yy * big.w + min(big.w, cx + rx), true)
            // 对准：往更像的方向挪，步子越来越小
            var bx = (cx * step).coerceIn(x0, x1); var by = (cy * step).coerceIn(y0, y1); var best = same(pic, bx, by, 0f); var q = max(1, step / 2 + 1)
            while (q > 0) { var moved = false; val ox = bx; val oy = by
                for (dy in -q..q step q) for (dx in -q..q step q) { val x = ox + dx; val y = oy + dy; if ((dx == 0 && dy == 0) || x !in x0..x1 || y !in y0..y1) continue; val v = same(pic, x, y, best); if (v > best) { best = v; bx = x; by = y; moved = true } }
                if (!moved) q /= 2 }
            if (best < like) continue
            val f = hit(bx, by, bx + pic.w, by + pic.h, (pic.w * pic.h * scale * scale).toInt(), best)
            val k = found.indexOfFirst { abs(it.x - f.x) * 2 < f.right - f.left && abs(it.y - f.y) * 2 < f.bottom - f.top }
            if (k < 0) found.add(f) else if (found[k].score < f.score) found[k] = f
        }
        found.sortByDescending { it.score }
        return if (found.size > limit) found.subList(0, limit) else found
    }

    private var less: Frame? = null; private var lessBy = 0
    /** 每 by × by 个点取平均，缩小的画面。同一帧常常要找好几张图，留着重复用。 */
    private fun small(by: Int): Frame {
        if (by == 1) return this
        less?.let { if (lessBy == by) return it }
        val sw = max(1, w / by); val sh = max(1, h / by); val o = IntArray(sw * sh); val all = by * by
        if (w < by || h < by) return this
        for (y in 0 until sh) for (x in 0 until sw) { var r = 0; var g = 0; var b = 0
            for (yy in y * by until y * by + by) { val row = yy * w; for (xx in x * by until x * by + by) { val c = px[row + xx]; r += c shr 16 and 255; g += c shr 8 and 255; b += c and 255 } }
            o[y * sw + x] = (r / all shl 16) or (g / all shl 8) or (b / all) }
        return Frame(sw, sh, o).also { less = it; lessBy = by }
    }

    /** 整张比一遍；已经不可能超过 need 就提前停，返回 -1。 */
    private fun same(pic: Frame, x: Int, y: Int, need: Float): Float {
        val total = 765L * pic.w * pic.h; val most = ((1 - need) * total).toLong(); var d = 0L
        for (yy in 0 until pic.h) { val a = (y + yy) * w + x; val b = yy * pic.w; for (xx in 0 until pic.w) d += gap(px[a + xx], pic.px[b + xx]); if (d > most) return -1f }
        return 1f - d.toFloat() / total
    }

    private fun gap(a: Int, b: Int) = abs((a shr 16 and 255) - (b shr 16 and 255)) + abs((a shr 8 and 255) - (b shr 8 and 255)) + abs((a and 255) - (b and 255))

    /** 和另一帧比，变了的占多少，0 到 1。用来判断画面动没动，隔点取样。 */
    fun changed(old: Frame, area: Area? = null): Float {
        if (old.w != w || old.h != h) return 1f
        val x0 = area?.let { inX(it.left) } ?: 0; val y0 = area?.let { inY(it.top) } ?: 0; val x1 = area?.let { inX(it.right) } ?: w; val y1 = area?.let { inY(it.bottom) } ?: h
        var n = 0; var c = 0
        for (y in y0 until y1 step 3) for (x in x0 until x1 step 3) { n++; if (gap(px[y * w + x], old.px[y * w + x]) > 48) c++ }
        return if (n == 0) 0f else c.toFloat() / n
    }

    /** 取出一块原始像素，每点四个字节：红、绿、蓝、透明。可以顺便缩小或放大到 tw × th，缩小时取平均。 */
    fun pixels(area: Area?, tw: Int, th: Int): ByteArray {
        val out = java.nio.ByteBuffer.allocate(tw * th * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN); out.asIntBuffer().put(scaled(area, tw, th)); return out.array()
    }

    /** 同上，每点一个数，顺序和 px 一样。 */
    fun scaled(area: Area?, tw: Int, th: Int): IntArray {
        val x0 = area?.let { inX(it.left) } ?: 0; val y0 = area?.let { inY(it.top) } ?: 0; val x1 = area?.let { inX(it.right) } ?: w; val y1 = area?.let { inY(it.bottom) } ?: h
        require(x1 > x0 && y1 > y0) { "区域是空的，或者在画面外面" }
        if (tw != x1 - x0 || th != y1 - y0) return resized(x0, y0, x1, y1, tw, th)
        val o = IntArray(tw * th); for (y in 0 until th) px.copyInto(o, y * tw, (y0 + y) * w + x0, (y0 + y) * w + x1); return o
    }

    private fun resized(x0: Int, y0: Int, x1: Int, y1: Int, tw: Int, th: Int): IntArray {
        val o = IntArray(tw * th); val sw = x1 - x0; val sh = y1 - y0
        for (y in 0 until th) { val a = y0 + (y.toLong() * sh / th).toInt(); val b = max(a + 1, y0 + ((y + 1L) * sh / th).toInt())
            for (x in 0 until tw) { val c = x0 + (x.toLong() * sw / tw).toInt(); val d = max(c + 1, x0 + ((x + 1L) * sw / tw).toInt())
                var r = 0; var g = 0; var u = 0; var t = 0; for (yy in a until b) for (xx in c until d) { val v = px[yy * w + xx]; r += v and 255; g += v shr 8 and 255; u += v shr 16 and 255; t += v ushr 24 }
                val n = (b - a) * (d - c); o[y * tw + x] = (r / n) or (g / n shl 8) or (u / n shl 16) or (t / n shl 24) } }
        return o
    }

    /** 换成和 other 一样的缩放，才能互相找。other 更精细时没法补出细节，返回空。 */
    fun like(other: Frame): Frame? {
        if (abs(scale - other.scale) < 0.01f) return this
        if (scale > other.scale) return null
        val k = scale / other.scale; val tw = max(1, (w * k).toInt()); val th = max(1, (h * k).toInt())
        return Frame(tw, th, resized(0, 0, w, h, tw, th), other.scale)
    }

    companion object {
        /** 0xRRGGBB 和内存里的顺序互换。 */
        fun flip(c: Int) = (c and 0xFF00) or (c shr 16 and 255) or (c and 255 shl 16)
    }
}
