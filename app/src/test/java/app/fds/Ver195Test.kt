package app.fds

import app.fds.tools.files.ZipPeek
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver195Test {
    @Test
    fun pngHeaderGivesSize() {
        val h = ByteArray(24)
        val sig = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte())
        sig.copyInto(h)
        h[19] = 154.toByte(); h[23] = 70
        assertEquals(154 to 70, ZipPeek.pngSize(h))
        assertNull(ZipPeek.pngSize(ByteArray(24)))
    }

    @Test
    fun overviewCountsFolders() {
        val (dirs, exts) = ZipPeek.overview(listOf("a/b/x.ini", "a/b/y.png", "a/c/z.ini", "mod-info.txt"), 2)
        assertEquals("a/b" to 2, dirs.first())
        assertEquals("ini" to 2, exts.first())
        assertTrue(ZipPeek.isText("units/a.ini") && !ZipPeek.isText("units/a.png"))
    }
}
