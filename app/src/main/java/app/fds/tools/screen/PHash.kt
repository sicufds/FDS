package app.fds.tools.screen

import kotlin.math.PI
import kotlin.math.cos

/**
 * Perceptual hash of a small picture, built to survive what a phone does to colours:
 * brighter or dimmer screen, grey-scale mode, higher or lower contrast, and dark mode (light and dark swapped).
 * It only looks at brightness, uses the shape of low-frequency patterns, and compares each one with the median.
 * A brightness shift changes nothing, a contrast change changes nothing, and swapping light and dark flips every bit,
 * which [distance] counts as the same picture.
 */
object PHash {
    const val SIZE = 32
    private const val LOW = 8
    private const val BITS = 63
    private const val MASK = (1L shl BITS) - 1

    private val cosTable: Array<DoubleArray> = Array(LOW) { u ->
        DoubleArray(SIZE) { x -> cos((2 * x + 1) * u * PI / (2 * SIZE)) }
    }

    /** Brightness (0..255) of a colour, the same formula whatever the colour mode. */
    fun luma(argb: Int): Double {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return 0.299 * r + 0.587 * g + 0.114 * b
    }

    /** [pixels] is SIZE x SIZE brightness values, row by row. Returns null for a flat picture (nothing to recognise). */
    fun compute(pixels: DoubleArray): Long? {
        require(pixels.size == SIZE * SIZE)
        var lo = Double.MAX_VALUE
        var hi = -Double.MAX_VALUE
        for (v in pixels) {
            if (v < lo) lo = v
            if (v > hi) hi = v
        }
        if (hi - lo < 12.0) return null
        val coef = DoubleArray(LOW * LOW - 1)
        var k = 0
        for (v in 0 until LOW) {
            for (u in 0 until LOW) {
                if (u == 0 && v == 0) continue
                var sum = 0.0
                for (y in 0 until SIZE) {
                    val cy = cosTable[v][y]
                    for (x in 0 until SIZE) {
                        sum += pixels[y * SIZE + x] * cosTable[u][x] * cy
                    }
                }
                coef[k++] = sum
            }
        }
        val sorted = coef.sorted()
        val median = sorted[BITS / 2] // the middle one of 63; negating every value negates it too, so a light/dark swap flips the bits
        var bits = 0L
        for (i in 0 until BITS) if (coef[i] > median) bits = bits or (1L shl i)
        return bits
    }

    /** Number of different bits, where a light/dark swap counts as no difference. 0 = same, 31 = unrelated. */
    fun distance(a: Long, b: Long): Int {
        val d = java.lang.Long.bitCount((a xor b) and MASK)
        return minOf(d, BITS - d)
    }

    /** Pictures with this distance or less count as the same one. */
    const val SAME = 6
}
