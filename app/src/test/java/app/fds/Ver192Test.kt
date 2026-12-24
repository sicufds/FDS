package app.fds

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class Ver192Test {
    private fun tmp(n: String) = File.createTempFile("fds", n).also { it.deleteOnExit() }

    @Test
    fun jsonCheck() {
        assertNotNull(WorkExam.checkJson(WorkExam.BAD_JSON))
        assertNull(WorkExam.checkJson("{\"name\":\"FDS\",\"ver\":1,\"tags\":[\"a\",\"b\"]}"))
        assertNotNull(WorkExam.checkJson("{\"name\":\"X\",\"ver\":1,\"tags\":[\"a\",\"b\"]}"))
    }

    @Test
    fun modCheck() {
        val orig = tmp(".zip"); WorkExam.makeMod(orig)
        val out = tmp(".zip")
        // 做一个正确的 x2 包
        ZipFile(orig).use { zi ->
            ZipOutputStream(out.outputStream()).use { zo ->
                for (e in zi.entries()) {
                    var b = zi.getInputStream(e).readBytes()
                    if (e.name.endsWith(".ini")) b = Regex("price: (\\d+)").replace(b.toString(Charsets.UTF_8)) { "price: " + it.groupValues[1].toInt() * 2 }.toByteArray()
                    zo.putNextEntry(ZipEntry(e.name)); zo.write(b); zo.closeEntry()
                }
            }
        }
        assertNull(WorkExam.checkMod(orig, out))
        assertNotNull(WorkExam.checkMod(orig, tmp(".none")))
    }

    @Test
    fun zipCheck() {
        val f = tmp(".zip")
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("a.txt")); z.write("hello".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("docs/b.txt")); z.write("world\n".toByteArray()); z.closeEntry()
        }
        assertNull(WorkExam.checkZip(f))
        assertEquals(16, WorkExam.CASES.size)
        assertEquals(16, WorkExam.CASES.map { it.id }.toSet().size)
        assertTrue(WorkExam.CASES.none { it.id == "w_tex" || it.id == "w_maxhp" })
    }
}
