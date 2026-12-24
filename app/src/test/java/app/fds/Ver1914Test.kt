package app.fds

import app.fds.tools.files.FormatCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver1914Test {
    @Test
    fun detectsCodeKinds() {
        assertEquals("py", FormatCheck.detect("a.py", ""))
        assertEquals("html", FormatCheck.detect("index.html", ""))
        assertEquals("js", FormatCheck.detect("x.js", ""))
    }

    @Test
    fun bracketsAndTags() {
        assertTrue(FormatCheck.check("py", "def f(x):\n    return (x + 1\n").errors.isNotEmpty())
        assertTrue(FormatCheck.check("py", "s = '(' # )\nprint(s)\n").errors.isEmpty())
        assertTrue(FormatCheck.check("js", "function a(){ return [1,2] }").errors.isEmpty())
        assertTrue(FormatCheck.check("js", "if (a) { b(); ").errors.isNotEmpty())
        assertTrue(FormatCheck.check("html", "<div><span>hi</div>").errors.isNotEmpty())
        assertTrue(FormatCheck.check("html", "<div><p>a<br><img src=x></div>").errors.isEmpty())
    }

    @Test
    fun quickStartsAndPacks() {
        assertEquals(4, Workbench.QUICK.size)
        assertTrue(ExtPacks.ALL.any { it.id == "check" } && ExtPacks.ALL.any { it.pip.isNotEmpty() })
    }
}
