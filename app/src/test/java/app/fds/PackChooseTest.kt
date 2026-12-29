package app.fds

import app.fds.tools.game.Broken
import app.fds.tools.game.Pack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PackChooseTest {
    private val names = listOf("00019560", "3", "ui/a.png", "x/a.png", "ui/b.png") + List(20_000) { "h%07x".format(it) }
    private fun go(s: String) = Pack.choose(names.indices.toList(), s, { it }, { names[it] })
    private fun bad(s: String) = assertThrows(s, Broken::class.java) { go(s) }.message!!

    @Test fun aNameIsNeverTakenForANumber() {
        assertEquals(0 to "name", go("00019560")); assertEquals(19560 to "id", go("19560")); assertEquals(19560 to "id", go("id:19560")); assertEquals(0 to "name", go("name:00019560"))
        assertEquals(4 to "name", go("b.png")); assertEquals(3 to "name", go("x\\a.png")); assertEquals(3 to "id", go("编号:3"))
    }
    @Test fun unclearOnesAreReported() {
        assertTrue("id:3" in bad("3")); assertEquals(3 to "id", go("id:3")); assertEquals(1 to "name", go("name:3"))
        bad("a.png"); bad("id:00019560"); bad("0002"); bad("-1"); bad("id:99999999")
    }
}
