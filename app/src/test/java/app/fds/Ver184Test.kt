package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Ver184Test {
    @Test
    fun namesAreSafeAndUnique() {
        assertEquals("设定 v2.docx", ProjectFileOps.safeName("/sdcard/Download/设定 v2.docx"))
        assertEquals("a_b.txt", ProjectFileOps.safeName("a:b.txt"))
        assertEquals("文件", ProjectFileOps.safeName("..."))
        val have = setOf("表.xlsx", "表 (2).xlsx")
        assertEquals("表 (3).xlsx", ProjectFileOps.uniqueName("表.xlsx") { it in have })
        assertEquals("新.txt", ProjectFileOps.uniqueName("新.txt") { it in have })
        assertEquals("512 B", ProjectFileOps.sizeText(512))
        assertEquals("1.5 KB", ProjectFileOps.sizeText(1536))
    }

    @Test
    fun readsTextAndWord() {
        val dir = createTempDir()
        val t = File(dir, "笔记.md").apply { writeText("# 标题\n内容") }
        assertEquals("# 标题\n内容", ProjectFileOps.textOf(t))
        val docx = File(dir, "设定.docx")
        java.util.zip.ZipOutputStream(docx.outputStream()).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("word/document.xml"))
            z.write("<w:document><w:body><w:p><w:r><w:t>魏玛共和国</w:t></w:r></w:p><w:p><w:r><w:t>1919</w:t></w:r></w:p></w:body></w:document>".toByteArray())
            z.closeEntry()
        }
        val out = ProjectFileOps.textOf(docx)!!
        assertTrue(out.contains("魏玛共和国") && out.contains("1919"))
        assertNull(ProjectFileOps.textOf(File(dir, "图.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }))
        dir.deleteRecursively()
    }
}
