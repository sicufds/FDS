package app.fds

import org.junit.Assert.*
import org.junit.Test

class MemoryLookTest {
    @Test fun theBiggestPartComesFirst() {
        val s = MemoryLook.line(mapOf("summary.total-pss" to "409600", "summary.java-heap" to "51200", "summary.graphics" to "204800", "summary.stack" to "500"))
        assertEquals("占用 400 MB（图形 200 MB、程序数据 50 MB）", s)
    }
    @Test fun nothingIsMadeUpWhenTheSystemDidNotRecordIt() { assertEquals("", MemoryLook.atExit(0, 0)); assertTrue("300 MB" in MemoryLook.atExit(307200, 0)) }
}
