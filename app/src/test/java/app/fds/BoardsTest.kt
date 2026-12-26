package app.fds

import app.fds.tools.device.StepList
import org.junit.Assert.*
import org.junit.Test
import java.util.Calendar

/** 1.9.294 四个主页：进度图形、步骤用时、任务结果和图标，都来自真实记录。 */
class BoardsTest {
    @Test fun finishedStepsNextToEachOtherAreOneLine() {
        assertEquals(listOf(0..1), Boards.runs(listOf(1, 1, 2, 0, 0))); assertEquals(listOf(0..1, 3..4), Boards.runs(listOf(1, 1, 3, 1, 1, 2)))
        assertEquals(listOf(3..4), Boards.runs(listOf(1, 1, 2, 0, 0), 0)); assertEquals(listOf(0..2), Boards.runs(listOf(1, 1, 1))); assertTrue(Boards.runs(emptyList()).isEmpty())
        for (n in 3..30) { val c = Boards.corners(n); assertEquals(n, c.size); assertEquals(-1f, c[0].y, .001f); assertTrue(c[1].x > 0); assertTrue(Boards.bottom(n) in .49f..1.001f) }
        assertEquals(1f, Boards.bottom(0)); assertEquals(.809f, Boards.bottom(5), .001f)
    }

    @Test fun stepTimesComeFromTheClockAndSurviveSaving() {
        val set = listOf("a", "b", "c").mapIndexed { i, t -> StepList.Step(t, from = if (i == 0) 1000L else 0) }
        // 没说「开始」直接标完成：从列出清单、或上一步做完那一刻算
        var s = StepList.mark(set, 1, "done", "看到了", 4000); assertEquals(3, s[0].took)
        s = StepList.mark(s, 2, "done", "看到了", 9000); assertEquals(5, s[1].took)
        s = StepList.mark(s, 3, "doing", "", 20_000); assertEquals(-1, s[2].took)
        s = StepList.mark(s, 3, "fail", "不行", 21_500); assertEquals(1, s[2].took)
        val back = StepList.fromJson(StepList.toJson(s)); assertEquals(listOf(3L, 5L, 1L), back.map { it.took })
        // 旧版本存下的清单没有时间：显示「完成」，不编一个
        assertEquals(-1, StepList.fromJson("""[{"t":"a","s":"done","n":""}]""")[0].took); assertEquals(-1, StepList.mark(listOf(StepList.Step("a")), 1, "done", "x", 5000)[0].took)
    }

    private fun task(reply: String?, vararg tools: String) = LogTasks.split("12-23 10:00:00  —— 新任务：t\n" + tools.joinToString("") { "12-23 10:00:01  AI 请求：$it {}\n" } + (reply?.let { "12-23 10:00:09  AI 回复：$it\n" } ?: "")).single()

    @Test fun taskResultIsReadFromTheLog() {
        assertEquals(LogTasks.Outcome.DONE, LogTasks.outcome(task("移好了"))); assertEquals(LogTasks.Outcome.STOPPED, LogTasks.outcome(task("已停止")))
        assertEquals(LogTasks.Outcome.OPEN, LogTasks.outcome(task(null)))
        for (r in listOf("连接 AI 失败：超时", "已达到最大步数，先停在这里", "任务跑了太久，已停", "（AI 没有返回内容）")) assertEquals(r, LogTasks.Outcome.FAILED, LogTasks.outcome(task(r)))
    }

    @Test fun iconFollowsTheMostUsedTool() {
        assertEquals("file", LogTasks.kind(task("x", "web.search", "file.op", "fs.list"))); assertEquals("web", LogTasks.kind(task("x", "web.search", "web.fetch", "file.op")))
        assertEquals("app", LogTasks.kind(task("x", "screen.tap", "app.open"))); assertEquals("time", LogTasks.kind(task("x", "calendar.add"))); assertEquals("", LogTasks.kind(task("x"))); assertEquals("", LogTasks.kind(task("x", "memory", "calc.eval")))
    }

    @Test fun listTimesUseTheLocalDay() {
        fun at(d: Int, h: Int, m: Int = 0) = Calendar.getInstance().apply { clear(); set(2026, 11, d, h, m) }.timeInMillis
        assertEquals("00:10", ChatList.timeText(at(23, 0, 10), at(23, 0, 30))); assertEquals("昨天", ChatList.timeText(at(22, 23, 50), at(23, 0, 30))); assertEquals("12月21日", ChatList.timeText(at(21, 9), at(23, 9)))
    }

    /** 小块里至少放得下两个字；常见手机的样子不变。 */
    @Test fun smallTilesAlwaysFitTheirWords() {
        for (w in listOf(320f, 350f, 372f, 560f)) assertEquals(SplitForm.PAIR, SplitForm.of(w, 1f))
        assertEquals(SplitForm.PAIR, SplitForm.of(280f, 1f)); assertEquals(SplitForm.PAIR, SplitForm.of(320f, 1.3f)); assertEquals(SplitForm.STACK, SplitForm.of(280f, 1.3f)); assertEquals(SplitForm.ROWS, SplitForm.of(280f, 2f)); assertEquals(SplitForm.ROWS, SplitForm.of(350f, 2f))
    }
}
