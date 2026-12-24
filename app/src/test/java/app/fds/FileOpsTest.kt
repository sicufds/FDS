package app.fds

import app.fds.tools.files.FileOps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FileOpsTest {
    private fun tmpDir(): File = File.createTempFile("fds-ops", "").also { it.delete(); it.mkdirs(); it.deleteOnExit() }

    @Test
    fun uniqueNameAddsNumber() {
        val d = tmpDir()
        File(d, "a.txt").writeText("x")
        assertEquals("a (1).txt", FileOps.uniqueIn(d, "a.txt").name)
        File(d, "a (1).txt").writeText("x")
        assertEquals("a (2).txt", FileOps.uniqueIn(d, "a.txt").name)
        assertEquals("b.txt", FileOps.uniqueIn(d, "b.txt").name)
    }

    @Test
    fun badNamesRejected() {
        for (n in listOf("", " ", "..", "a/b")) {
            try { FileOps.checkName(n); assertTrue("should reject '$n'", false) } catch (e: IllegalStateException) {}
        }
        assertEquals("ok.txt", FileOps.checkName(" ok.txt "))
    }

    @Test
    fun mkdirNewTextAndPaste() {
        val d = tmpDir()
        val sub = FileOps.mkdir(d, "sub")
        assertTrue(sub.isDirectory)
        val t = FileOps.newText(d, "n.txt")
        t.writeText("hi")
        val copy = FileOps.paste(t, sub, false)
        assertEquals("hi", copy.readText())
        assertTrue(t.exists())
        val again = FileOps.paste(t, sub, false)
        assertEquals("n (1).txt", again.name)
    }

    @Test
    fun cannotPasteFolderIntoItself() {
        val d = tmpDir()
        val sub = FileOps.mkdir(d, "sub")
        try { FileOps.paste(d, sub, false); assertTrue(false) } catch (e: IllegalStateException) {}
    }

    @Test
    fun zipContainsFile() {
        val d = tmpDir()
        File(d, "f.txt").writeText("data")
        val z = FileOps.zip(File(d, "f.txt"))
        assertTrue(z.exists() && z.length() > 0)
        assertEquals("f.zip", z.name)
    }

    @Test
    fun textFileDetection() {
        val d = tmpDir()
        val t = File(d, "a.md").also { it.writeText("x") }
        val b = File(d, "a.png").also { it.writeText("x") }
        assertTrue(FileOps.isTextFile(t))
        assertTrue(!FileOps.isTextFile(b))
        assertEquals("2.0 MB", FileOps.sizeText(2L * 1024 * 1024))
    }
}
