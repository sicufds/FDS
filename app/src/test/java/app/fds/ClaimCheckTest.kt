package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaimCheckTest {
    @Test fun findsClaimedFiles() {
        val a = "做好了：表格在 files/report.xlsx，已存到 手机:/Download/报告.pdf。"
        val c = ClaimCheck.claimed(a)
        assertEquals(listOf("files/report.xlsx" to true, "Download/报告.pdf" to false), c)
    }

    @Test fun deletedFilesAreNotChecked() {
        assertTrue(ClaimCheck.claimed("已删除 files/old.txt，新文件是 files/new.txt").map { it.first } == listOf("files/new.txt"))
    }

    @Test fun gateSelfTestPasses() {
        assertTrue(SelfCheck.gate().ok)
    }
}
