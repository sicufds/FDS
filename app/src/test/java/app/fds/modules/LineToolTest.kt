package app.fds.modules

import org.junit.Test
import org.junit.Assert.*

class LineToolTest {
    @Test fun transform() {
        assertEquals("a\nb", LineTool.run(LineTool.SAMPLE, " b\r\na\nb\n "))
        assertEquals("2", LineTool.run("FDS-LINES/1\nkeep OK\ndrop old\nfield 2\nunique\ncount", "OK,a\nOK,b\nOK,a\nold OK,c\nno,d"))
        assertEquals("y\nx", LineTool.run("FDS-LINES/1\nafter =\nbefore ;\nreverse", "a=x;1\nb=y;2"))
    }
    @Test fun rejects() {
        for (op in listOf("field 0","field x","exec","sort\n".repeat(17),"keep "+"x".repeat(2048)))
            assertTrue(runCatching { LineTool.run("FDS-LINES/1\n"+op,"") }.isFailure)
        for (s in listOf("a".repeat(16001),"\n".repeat(2000)))
            assertTrue(runCatching { LineTool.run(LineTool.SAMPLE,s) }.isFailure)
    }
}
