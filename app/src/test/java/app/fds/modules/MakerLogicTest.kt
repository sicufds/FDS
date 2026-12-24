package app.fds.modules

import org.junit.Assert.*
import org.junit.Test

class MakerLogicTest {
    private fun s(t: String, r: ModuleMaker.Role = ModuleMaker.Role.REFERENCE) = ModuleMaker.Source(r, t)
    @Test fun validates() {
        assertTrue(MakerLogic.problems("法律助手", "常用法条", listOf(s("x"))).isEmpty())
        assertTrue(MakerLogic.problems("", "a", listOf(s("x"))).isNotEmpty())
        assertTrue(MakerLogic.problems("a", "", listOf(s("x"))).isNotEmpty())
        assertTrue(MakerLogic.problems("a", "b", emptyList()).isNotEmpty())
        assertTrue(MakerLogic.problems("a", "b", listOf(s("  "))).isNotEmpty())
        assertTrue(MakerLogic.problems("x".repeat(49), "b", listOf(s("x"))).isNotEmpty())
        assertTrue(MakerLogic.problems("a", "b", List(65) { s("x") }).isNotEmpty())
    }
    @Test fun draftNormalizes() {
        val d = MakerLogic.draft(" t ", " s ", listOf(s("a\r\nb")))
        assertEquals("t", d.title); assertEquals("a\nb", d.sources[0].text); assertNull(d.replacing)
    }
    @Test fun examplesFormatted() {
        val t = MakerLogic.examplesText(listOf(app.fds.Examples.Ex(1, "q1", "a1"), app.fds.Examples.Ex(2, "q2", "a2")))
        assertTrue(t.startsWith("问：q1\n答：a1")); assertTrue(t.contains("---"))
    }
    @Test fun offStaysOff() { assertFalse(ModuleMaker.current.ready) }
}
