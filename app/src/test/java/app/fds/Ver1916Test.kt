package app.fds

import org.junit.Assert.assertEquals
import org.junit.Test

class Ver1916Test {
    @Test
    fun diffAndPickPerHunk() {
        val a = listOf("a", "b", "c", "d", "e")
        val b = listOf("a", "B", "c", "d", "E", "f")
        val ops = FocusBench.diff(a, b)
        val hs = FocusBench.hunks(ops)
        assertEquals(2, hs.size)
        assertEquals(b, FocusBench.apply(ops, emptySet()))
        assertEquals(a, FocusBench.apply(ops, setOf(0, 1)))
        assertEquals(listOf("a", "b", "c", "d", "E", "f"), FocusBench.apply(ops, setOf(0)))
    }
}
