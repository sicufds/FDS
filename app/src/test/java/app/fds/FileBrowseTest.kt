package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FileBrowseTest {
    @Test fun foldersFirstHiddenSkippedSearchRecursive() {
        val root = File(System.getProperty("java.io.tmpdir"), "fb_" + System.nanoTime()).apply { mkdirs() }
        File(root, "repos/x").mkdirs(); File(root, "repos/x/big.bin").writeBytes(ByteArray(100))
        File(root, ".cache").mkdirs()
        File(root, "files/sub").mkdirs()
        File(root, "files/sub/report.csv").writeText("a,b")
        File(root, "a.txt").writeText("hello world")
        val top = FileBrowse.list(root, root, "name", "")
        assertEquals(listOf("files", "a.txt"), top.map { it.file.name })
        assertTrue(top[0].dir)
        assertEquals(1, top[0].count)
        val found = FileBrowse.list(root, root, "time", "report")
        assertEquals(listOf("report.csv"), found.map { it.file.name })
        assertFalse(FileBrowse.list(root, root, "time", "big").any { it.file.name == "big.bin" })
        assertEquals("1.00 GB", FileBrowse.human(1024L * 1024 * 1024))
        root.deleteRecursively()
    }
}
