package app.fds

import org.junit.Assert.*
import org.junit.Test

class UndoLinesTest {
    private fun e(id: Int, tool: String, shown: String, existed: Boolean, group: Int = id, undone: Boolean = false, from: String? = null, phone: String? = null) =
        UndoLog.Entry(id, 0L, tool, "/x/$shown", shown, existed, undone, group, from = from, phone = phone)

    @Test fun oneOperationIsOneLine() {
        val l = UndoLog.lines(listOf(
            e(1, "fs.move", "a.apk", true), e(2, "fs.move", "b/a.apk", false, group = 1),
            e(3, "fs.move", "c → d/c", false, from = "/x/c"), e(4, "fs.edit", "会议.txt", true, phone = "phone:1"),
            e(5, "ws.export", "一.txt", false), e(6, "ws.export", "二.txt", false, group = 5), e(7, "fs.write", "n.txt", false, undone = true)))
        assertEquals(listOf("#7", "#5", "#4", "#3", "#1"), l.map { it.substringBefore(' ') })
        assertTrue(l[0], l[0].contains("新建  n.txt") && l[0].endsWith("（已撤回）")); assertTrue(l[1], l[1].endsWith("一.txt 等 2 个文件"))
        assertTrue(l[2], l[2].endsWith("修改  会议.txt")); assertTrue(l[3], l[3].endsWith("移动/改名  c → d/c")); assertTrue(l[4], l[4].endsWith("移动/改名  a.apk → b/a.apk"))
    }
}
