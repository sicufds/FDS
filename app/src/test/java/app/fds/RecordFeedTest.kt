package app.fds

import app.fds.relay.GateLog
import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar

class RecordFeedTest {
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0) = Calendar.getInstance().apply { clear(); set(y, mo - 1, d, h, mi, 0) }.timeInMillis
    private val now = at(2027, 1, 2, 10)

    @Test fun logTimesHaveNoYearSoDecemberSeenInJanuaryIsLastYear() {
        assertEquals(at(2027, 1, 2, 9, 30), RecordFeed.time("01-02 09:30:00", now)); assertEquals(at(2026, 12, 31, 23), RecordFeed.time("12-31 23:00:00", now)); assertEquals(0L, RecordFeed.time("", now))
    }

    @Test fun tasksFilesAndBlocksShareOneTimeline() {
        val log = "01-01 08:00:00  —— 新任务：旧任务\n01-01 08:01:00  AI 回复：好\n01-02 09:00:00  —— 新任务：整理\n01-02 09:02:00  AI 回复：完成\n"
        fun e(id: Int, g: Int, h: Int, undone: Boolean) = UndoLog.Entry(id, at(2027, 1, 2, h), "fs.write", "/a/$id.txt", "Download/$id.txt", true, undone, g)
        val files = RecordFeed.files(listOf(e(1, 1, 7, false), e(2, 1, 7, false), e(3, 3, 8, true)))
        assertEquals(listOf("修改 2 个文件", "修改 3.txt"), files.map { it.title }); assertEquals(listOf(false, true), files.map { it.undone }); assertEquals(2, files[0].entry)
        val all = RecordFeed.tasks(log, now) + files + RecordFeed.blocked(listOf(GateLog.Item(at(2027, 1, 2, 9, 30), "screen.tap", "改权限", "不允许")))
        val days = RecordFeed.days(all, now)
        assertEquals(listOf("今天", "昨天"), days.map { it.first }); assertEquals(listOf("改权限", "整理", "修改 3.txt", "修改 2 个文件"), days[0].second.map { it.title })
        assertTrue(days[0].second[1].note.contains("完成")); assertEquals(4, RecordFeed.today(all, now).size)
        assertEquals(setOf(7, 8, 9), RecordFeed.hours(all, now).withIndex().filter { it.value > 0 }.map { it.index }.toSet())
        assertEquals(0, RecordFeed.today(RecordFeed.tasks(log, now), at(2027, 1, 3, 1)).size)
    }

    @Test fun terminalWritesEachMinuteOnce() {
        val l = listOf(at(2027, 1, 2, 9, 1), at(2027, 1, 2, 9, 1) + 30_000, at(2027, 1, 2, 9, 2)).map { AiTerminal.Line(it, "call", "", "x") }
        assertEquals(listOf("09:01", null, "09:02"), l.indices.map { terminalMinute(l, it) })
    }
}
