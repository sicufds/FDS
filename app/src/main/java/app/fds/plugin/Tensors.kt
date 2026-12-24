package app.fds.plugin

import app.fds.plugin.wire.ModelWire
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 模型的一个输入或输出。shape 里小于 1 的是「不固定」。 */
internal class Spec(val name: String, val type: String, val shape: LongArray)
/** 准备好要送进模型的一个输入。write：把 size 个字节写进给定的位置，不用在中间再存一份。 */
internal class TensorIn(val name: String, val type: String, val shape: LongArray, val size: Int, val write: (ByteBuffer) -> Unit)

/** 把画面和数字变成模型要的样子。 */
internal object Tensors {
    /** range：0 到 255 的颜色变成哪一段；之后再减 mean、除以 std。 */
    class Look(val area: Frame.Area? = null, val width: Int = 0, val height: Int = 0, val bgr: Boolean = false, val from: Float = 0f, val to: Float = 1f, val mean: FloatArray = FloatArray(0), val std: FloatArray = FloatArray(0))

    private fun size(type: String, shape: LongArray): Int {
        val w = ModelWire.WIDTH[type] ?: throw IllegalArgumentException("模型要的数字类型是 $type，暂不支持")
        var n = w.toLong(); for (d in shape) { require(d > 0) { "形状不对：${shape.toList()}" }; n *= d; require(n <= ModelWire.MAX_BYTES) { "输入太大" } }
        return n.toInt()
    }

    /** 画面缩放到模型要的大小，再排成模型要的顺序：看形状里哪一维是 1、3 或 4，就知道颜色排在前面还是后面。 */
    fun picture(f: Frame, s: Spec, o: Look): TensorIn {
        val d = s.shape; val at = d.size - 3
        require(at in 0..1) { "输入「${s.name}」的形状是 ${d.toList()}，不是一张图。请自己准备数字" }
        val first = d[at] == 3L || d[at] == 4L || (d[at] == 1L && d[at + 2] !in 3L..4L); val c = (if (first) d[at] else d[at + 2]).toInt()
        require(c in setOf(1, 3, 4)) { "看不出「${s.name}」的颜色排在哪一维，形状是 ${d.toList()}。请自己准备数字" }
        val a = o.area; val fh = d[if (first) at + 1 else at].toInt(); val fw = d[if (first) at + 2 else at + 1].toInt()
        val w = if (fw > 0) fw else if (o.width > 0) o.width else a?.let { ((it.right - it.left) / f.scale).toInt() } ?: f.w
        val h = if (fh > 0) fh else if (o.height > 0) o.height else a?.let { ((it.bottom - it.top) / f.scale).toInt() } ?: f.h
        require(w in 1..8192 && h in 1..8192) { "画面大小不对：$w × $h" }
        val shape = (if (at == 1) longArrayOf(1) else LongArray(0)) + (if (first) longArrayOf(c.toLong(), h.toLong(), w.toLong()) else longArrayOf(h.toLong(), w.toLong(), c.toLong()))
        val px = f.scaled(a, w, h)
        // 每个颜色通道先把 256 种结果算好，之后只查表
        fun of(l: FloatArray, i: Int, none: Float) = if (l.isEmpty()) none else l[if (l.size == 1) 0 else i.coerceAtMost(l.size - 1)]
        val table = Array(c) { i -> FloatArray(256) { v -> (o.from + v / 255f * (o.to - o.from) - of(o.mean, i, 0f)) / of(o.std, i, 1f) } }
        fun part(p: Int, i: Int): Int = if (c == 1) ((p and 255) * 299 + (p shr 8 and 255) * 587 + (p shr 16 and 255) * 114 + 500) / 1000
            else if (i == 3) p ushr 24 else p shr (if (o.bgr) 2 - i else i) * 8 and 255
        return TensorIn(s.name, s.type, shape, size(s.type, shape)) { b ->
            val put: (Int, Int) -> Unit = when (s.type) {
                "float32" -> { val t = b.asFloatBuffer(); { i, v -> t.put(table[i][v]) } }
                "float16" -> { val t = b.asShortBuffer(); { i, v -> t.put(half(table[i][v])) } }
                "uint8" -> { _, v -> b.put(v.toByte()) }
                "int8" -> { _, v -> b.put((v - 128).toByte()) }
                else -> throw IllegalArgumentException("「${s.name}」要的是 ${s.type}，画面不能直接变成它。请自己准备数字")
            }
            if (first) for (i in 0 until c) for (p in px) put(i, part(p, i)) else for (p in px) for (i in 0 until c) put(i, part(p, i))
        }
    }

    /** 代码里自己准备的数字。float16 的模型也收 float32，在这里换。 */
    fun numbers(s: Spec, data: ByteArray, shape: LongArray): TensorIn {
        val n = size(s.type, shape); val half = s.type == "float16"
        require(data.size == if (half) n * 2 else n) { "「${s.name}」按形状 ${shape.toList()} 要 ${n / ModelWire.WIDTH.getValue(s.type)} 个数，给的个数不对" }
        for ((i, d) in s.shape.withIndex()) require(s.shape.size == shape.size && (d < 1 || d == shape[i])) { "「${s.name}」要的形状是 ${s.shape.toList()}，给的是 ${shape.toList()}" }
        return TensorIn(s.name, s.type, shape, n) { b -> if (half) { val from = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer(); val to = b.asShortBuffer(); while (from.hasRemaining()) to.put(half(from.get())) } else b.put(data) }
    }

    /** 32 位小数换成 16 位，四舍六入五成双。 */
    fun half(v: Float): Short {
        val x = v.toRawBits(); val sign = x ushr 16 and 0x8000; val e = (x ushr 23 and 255) - 112; val m = x and 0x7FFFFF
        return when {
            e >= 31 -> sign or 0x7C00 or (if ((x ushr 23 and 255) == 255 && m != 0) 0x200 else 0)
            e <= 0 -> if (e < -10) sign else { val f = m or 0x800000; val s = 14 - e; val q = f ushr s; val r = f and (1 shl s) - 1; val mid = 1 shl s - 1; sign or if (r > mid || (r == mid && q and 1 == 1)) q + 1 else q }
            else -> { val q = (e shl 10) or (m ushr 13); val r = m and 0x1FFF; sign or if (r > 0x1000 || (r == 0x1000 && q and 1 == 1)) q + 1 else q }
        }.toShort()
    }
}
