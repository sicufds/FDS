package app.fds

import app.fds.tools.code.LuaSandbox
import org.junit.Assert.*
import org.junit.Test

class LuaSandboxTest {
    private fun live() = Thread.getAllStackTraces().keys.count { it.name == "fds-lua" && it.isAlive }

    @Test fun computes() {
        val r = LuaSandbox.run("local s=0 for i=1,10 do s=s+i end print(s) return ('ab'):rep(2)", 3000)
        assertEquals("55\n", r.output); assertEquals("abab", r.result); assertNull(r.error); assertFalse(r.timedOut)
    }

    @Test fun endlessLoopReallyStopsEvenInsidePcallOrCoroutine() {
        for (code in listOf("while true do end", "while true do pcall(function() while true do end end) end",
            "local c=coroutine.wrap(function() while true do end end) while true do pcall(c) end")) {
            assertTrue(code, LuaSandbox.run(code, 300).timedOut)
            Thread.sleep(300)
            assertEquals(code, 0, live())
        }
    }

    @Test fun noFilesLoadersOrDebug() {
        for (n in listOf("io", "os", "require", "package", "dofile", "loadfile", "luajava", "debug"))
            assertEquals(n, "nil", LuaSandbox.run("return type($n)", 3000).result)
        assertNotNull(LuaSandbox.run("return ('x'):rep(100000000)", 3000).error)
    }
}
