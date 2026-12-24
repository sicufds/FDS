package app.fds

import app.fds.tools.screen.IconLabelStore
import app.fds.tools.screen.PHash
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PHashTest {
    private fun gear(): DoubleArray = DoubleArray(PHash.SIZE * PHash.SIZE) { i ->
        val x = i % PHash.SIZE - 16
        val y = i / PHash.SIZE - 16
        if (x * x + y * y < 100 && (x * x + y * y > 30 || (x > 2))) 220.0 else 40.0
    }

    private fun bars(): DoubleArray = DoubleArray(PHash.SIZE * PHash.SIZE) { i ->
        if ((i % PHash.SIZE) % 8 < 4 && (i / PHash.SIZE) < 20) 230.0 else 30.0
    }

    @Test
    fun brightnessAndContrastDoNotChangeIt() {
        val a = PHash.compute(gear())!!
        val brighter = PHash.compute(gear().map { it * 0.6 + 70 }.toDoubleArray())!!
        assertTrue(PHash.distance(a, brighter) <= 2)
    }

    @Test
    fun darkModeSwapCountsAsSame() {
        val a = PHash.compute(gear())!!
        val inverted = PHash.compute(gear().map { 255 - it }.toDoubleArray())!!
        assertTrue(PHash.distance(a, inverted) <= 2)
    }

    @Test
    fun differentIconsAreFarApart() {
        assertTrue(PHash.distance(PHash.compute(gear())!!, PHash.compute(bars())!!) > PHash.SAME)
    }

    @Test
    fun flatPictureHasNoHash() {
        assertNull(PHash.compute(DoubleArray(PHash.SIZE * PHash.SIZE) { 128.0 }))
    }

    @Test
    fun greyscaleLumaIsSame() {
        val colour = 0xFF3366CC.toInt()
        val l = PHash.luma(colour)
        val grey = (l.toInt() shl 16) or (l.toInt() shl 8) or l.toInt()
        assertEquals(l, PHash.luma(grey or (0xFF shl 24)), 1.5)
    }

    @Test
    fun storeFindsAndCorrects() {
        val f = File.createTempFile("icons", ".json")
        val s = IconLabelStore(f)
        val h = PHash.compute(gear())!!
        assertNull(s.find("a.b", h, 48, 48))
        s.put("a.b", h, "设置", 48, 48)
        assertEquals("设置", s.find("a.b", h, 50, 46)?.label)
        assertNull(s.find("other.app", h, 48, 48))
        s.put("a.b", h, "齿轮", 48, 48)
        assertEquals(1, s.count())
        assertEquals("齿轮", IconLabelStore(f).find("a.b", h, 48, 48)?.label)
        assertNotNull(s.find("a.b", PHash.compute(gear().map { 255 - it }.toDoubleArray())!!, 48, 48))
        f.delete()
    }
}
