package app.fds

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Ver185Test {
    private fun zip(f: File, vararg items: Pair<String, String>) {
        java.util.zip.ZipOutputStream(f.outputStream()).use { z ->
            for ((n, t) in items) {
                z.putNextEntry(java.util.zip.ZipEntry(n))
                z.write(t.toByteArray())
                z.closeEntry()
            }
        }
    }

    @Test
    fun htmlBecomesText() {
        val out = ProjectFileOps.htmlText("<p>你好&amp;世界</p><script>var x=1</script><br>二")
        assertTrue(out.contains("你好&世界"))
        assertTrue(out.contains("二"))
        assertFalse(out.contains("var x"))
        assertFalse(out.contains("<"))
    }

    @Test
    fun readsZipEpubAndHtmlFiles() {
        val dir = createTempDir()
        val z = File(dir, "素材.zip")
        zip(z, "a.txt" to "hello", "pic.png" to "xx")
        val zt = ProjectFileOps.textOf(z)!!
        assertTrue(zt.contains("2 个文件"))
        assertTrue(zt.contains("pic.png"))
        assertTrue(zt.contains("【a.txt】") && zt.contains("hello"))
        val e = File(dir, "书.epub")
        zip(e, "OEBPS/ch1.xhtml" to "<html><body><p>第一章</p></body></html>", "OEBPS/ch2.xhtml" to "<p>第二章</p>")
        val et = ProjectFileOps.textOf(e)!!
        assertTrue(et.indexOf("第一章") in 0 until et.indexOf("第二章"))
        val h = File(dir, "页.html").apply { writeText("<h1>标题</h1><p>正文</p>") }
        val ht = ProjectFileOps.textOf(h)!!
        assertTrue(ht.contains("标题") && ht.contains("正文") && !ht.contains("<h1>"))
        assertTrue("jpg" in ProjectFileOps.IMAGE_EXT && "png" in ProjectFileOps.IMAGE_EXT)
        dir.deleteRecursively()
    }
}
