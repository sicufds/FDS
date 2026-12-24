package app.fds.plugin

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TensorsTest {
    /** 左红右蓝，2×1。 */
    private val two = Frame(2, 1, intArrayOf(0xFF0000FF.toInt(), 0xFFFF0000.toInt()))
    private fun bytes(t: TensorIn) = ByteBuffer.allocate(t.size).order(ByteOrder.LITTLE_ENDIAN).also { t.write(it); it.rewind() }
    private fun floats(t: TensorIn) = bytes(t).asFloatBuffer().let { b -> List(b.remaining()) { b.get() } }
    private fun no(what: String, go: () -> Unit) = try { go(); throw AssertionError("should fail") } catch (e: IllegalArgumentException) { assertTrue(e.message, what in e.message.orEmpty()) }

    @Test fun picturesAreLaidOutTheWayTheModelWants() {
        fun of(shape: LongArray, look: Tensors.Look = Tensors.Look(), type: String = "float32") = Tensors.picture(two, Spec("x", type, shape), look)
        // 颜色在前：先全部红，再全部绿，再全部蓝
        of(longArrayOf(1, 3, 1, 2)).let { assertEquals(listOf(1L, 3L, 1L, 2L), it.shape.toList()); assertEquals(listOf(1f, 0f, 0f, 0f, 0f, 1f), floats(it)) }
        // 颜色在后：一点一点来；大小不固定时用画面自己的
        of(longArrayOf(-1, -1, -1, 3)).let { assertEquals(listOf(1L, 1L, 2L, 3L), it.shape.toList()); assertEquals(listOf(1f, 0f, 0f, 0f, 0f, 1f), floats(it)) }
        assertEquals(listOf(0f, 0f, 1f, 1f, 0f, 0f), floats(of(longArrayOf(1, 1, 2, 3), Tensors.Look(bgr = true))))
        assertEquals(listOf(1f, -1f, -1f, -1f, -1f, 1f), floats(of(longArrayOf(1, 1, 2, 3), Tensors.Look(from = -1f, to = 1f))))
        assertEquals(listOf(255f, 0f, 0f, 0f, 0f, 255f), floats(of(longArrayOf(1, 2, 3), Tensors.Look(to = 255f))))
        assertEquals(listOf(5f, -1f, -3f, 0f, -1f, -1f), floats(of(longArrayOf(1, 1, 2, 3), Tensors.Look(mean = floatArrayOf(0f, 0.5f, 1.5f), std = floatArrayOf(0.2f, 0.5f, 0.5f)))).map { Math.round(it * 1000) / 1000f })
        // 缩放：两个点并成一个，红蓝各一半
        assertEquals(listOf(127, 0, 127), of(longArrayOf(1, 1, 1, 3), type = "uint8").let { t -> bytes(t).let { b -> List(3) { b.get().toInt() and 255 } } }); assertEquals(3, of(longArrayOf(1, 1, 1, 3), type = "uint8").size)
        // 单色：按人眼的明暗
        assertEquals(listOf(76, 29), of(longArrayOf(1, 1, 1, 2), type = "uint8").let { t -> bytes(t).let { b -> List(2) { b.get().toInt() and 255 } } })
        assertEquals(listOf(0x3C00, 0, 0, 0, 0, 0x3C00), bytes(of(longArrayOf(1, 3, 1, 2), type = "float16")).asShortBuffer().let { b -> List(6) { b.get().toInt() } })
        assertEquals(listOf(1L, 3L, 4L, 6L), of(longArrayOf(1, 3, -1, -1), Tensors.Look(width = 6, height = 4)).shape.toList())
    }

    @Test fun shapesThatAreNotPicturesAreExplained() {
        no("不是一张图") { Tensors.picture(two, Spec("x", "float32", longArrayOf(1, 10)), Tensors.Look()) }
        no("颜色排在哪一维") { Tensors.picture(two, Spec("x", "float32", longArrayOf(1, 7, 8, 9)), Tensors.Look()) }
        no("暂不支持") { Tensors.picture(two, Spec("x", "string", longArrayOf(1, 3, 1, 2)), Tensors.Look()) }
        no("要 6 个数") { Tensors.numbers(Spec("x", "float32", longArrayOf(1, 6)), ByteArray(20), longArrayOf(1, 6)) }
        no("要的形状是") { Tensors.numbers(Spec("x", "float32", longArrayOf(1, 6)), ByteArray(24), longArrayOf(2, 3)) }
        no("输入太大") { Tensors.numbers(Spec("x", "float32", longArrayOf(-1, -1)), ByteArray(0), longArrayOf(100_000, 100_000)) }
    }

    @Test fun numbersGoInAsTheyAre() {
        val b = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(1f).putFloat(-2.5f).array()
        assertEquals(b.toList(), bytes(Tensors.numbers(Spec("x", "float32", longArrayOf(-1)), b, longArrayOf(2))).array().toList())
        assertEquals(listOf(0x3C00, 0xC100), bytes(Tensors.numbers(Spec("x", "float16", longArrayOf(2)), b, longArrayOf(2))).asShortBuffer().let { s -> List(2) { s.get().toInt() and 0xFFFF } })
    }

    /** 和 numpy 的结果逐个对过。 */
    @Test fun halfPrecisionRoundsLikeEveryoneElse() {
        for ((v, w) in listOf(0.0f to 0, -0.0f to 32768, 1.0f to 15360, -2.5f to 49408, 0.1f to 11878, 65504.0f to 31743, 65519.9f to 31743, 65520.0f to 31744, 1e6f to 31744, -1e6f to 64512,
            5.96e-8f to 1, 2.98e-8f to 0, 2.99e-8f to 1, 1e-9f to 0, 0.33333334f to 13653, Float.POSITIVE_INFINITY to 31744)) assertEquals("$v", w, Tensors.half(v).toInt() and 0xFFFF)
        assertEquals(0x7E00, Tensors.half(Float.NaN).toInt() and 0x7E00)
    }
}
