package app.fds

import app.fds.tools.device.CodeSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver194Test {
    @Test
    fun grepFindsLines() {
        val text = "package a\nfun foo() = 1\n\nval x = foo()\n"
        val hits = CodeSearch.matches(text, CodeSearch.regexOf("foo\\(", false), 10)
        assertEquals(listOf(2, 4), hits.map { it.first })
        // 写错的正则当普通文字
        assertEquals(1, CodeSearch.matches("a(b", CodeSearch.regexOf("a(b", false), 10).size)
        assertEquals(1, CodeSearch.matches(text, CodeSearch.regexOf("FOO", true), 1).size)
    }

    @Test
    fun rmProtectsUserStuff() {
        val p = CodeSearch::isProtected
        assertTrue(p("files/inbox/a.rwmod") && p("repos/fds-android") && p("files") && p(""))
        assertFalse(p("files/out/a.png") || p("repos/fds-android/tmp.py") || p("g.py"))
    }
}
