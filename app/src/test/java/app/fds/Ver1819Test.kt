package app.fds

import app.fds.tools.device.CodeWorkspace
import app.fds.tools.files.DataFiles
import app.fds.tools.files.FsWriteRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver1819Test {
    @Test
    fun exportFindsShortNames() {
        val c = DataFiles.candidates("包.rwmod")
        assertEquals("包.rwmod", c.first())
        assertTrue(c.contains("files/包.rwmod") && c.contains("files/out/包.rwmod"))
        assertTrue(DataFiles.candidates("files/out/a.png").contains("files/out/a.png"))
        assertTrue(DataFiles.candidates("  ").isEmpty())
        assertEquals("Download/a.png", DataFiles.destName("Download/", "a.png"))
        assertEquals("Download/b.png", DataFiles.destName("Download/b.png", "a.png"))
    }

    @Test
    fun noFakeBinaryWrites() {
        assertTrue(FsWriteRules.isBinary("manor_t1.png"))
        assertTrue(FsWriteRules.isBinary("x.RWMOD"))
        assertFalse(FsWriteRules.isBinary("清单.txt"))
    }

    @Test
    fun failTextHasError() {
        val t = CodeWorkspace.failText("NameError: x", "a.py 第 3 行", "print(x)", "step1\n")
        assertTrue(t.contains("NameError") && t.contains("第 3 行") && t.contains("step1"))
        assertTrue(!app.fds.core.policy.ToolConsent.each("code.exec") && app.fds.core.policy.ToolConsent.each("code.run") && app.fds.core.policy.ToolConsent.each("fs.delete"))
    }
}
