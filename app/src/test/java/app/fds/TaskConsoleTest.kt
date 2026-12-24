package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskConsoleTest {
    @Test fun tracksCurrentPendingAndErrors() {
        TaskConsole.begin("整理下载文件夹")
        TaskConsole.setPlan("1. 列出文件\n2. 分类")
        TaskConsole.feed("AI 请求：fs.list {\"path\":\"Download\"}")
        var s = TaskConsole.snapshot()
        assertEquals("整理下载文件夹", s.goal)
        assertEquals("fs.list", s.current!!.tool)
        TaskConsole.feed("等待你批准：移动 3 个文件")
        s = TaskConsole.snapshot()
        assertNotNull(s.pending)
        TaskConsole.feed("fs.move → 失败（target_not_allowed）：不能动")
        s = TaskConsole.snapshot()
        assertNull(s.current)
        assertNull(s.pending)
        assertEquals(1, s.errors)
        TaskConsole.feed("fs.list → 成功")
        assertEquals(1, TaskConsole.snapshot().errors)
        TaskConsole.finish("做完了")
        assertTrue(TaskConsole.snapshot().finished)
    }

    @Test fun resumeKeepsGoalAndNewTaskResets() {
        TaskConsole.begin("目标A")
        TaskConsole.begin(Checkpoint.RESUME_TAG + "【任务接力】xxx")
        assertEquals("目标A", TaskConsole.snapshot().goal)
        TaskConsole.begin("目标B")
        assertEquals("目标B", TaskConsole.snapshot().goal)
        assertEquals("", TaskConsole.snapshot().plan)
    }

    @Test fun keepsOnlyRecentItems() {
        TaskConsole.begin("长任务")
        for (i in 1..100) TaskConsole.feed("x$i → 成功")
        assertTrue(TaskConsole.snapshot().recent.size <= 40)
    }

    @Test fun changeGoalKeepsStepsAndMarksPlanStale() {
        TaskConsole.begin("旧目标")
        TaskConsole.setPlan("1. 做A")
        TaskConsole.feed("a.b → 成功")
        TaskConsole.changeGoal("新目标")
        val s = TaskConsole.snapshot()
        assertEquals("新目标", s.goal)
        assertTrue(s.plan.startsWith("（改目标前的方案）"))
        assertTrue(s.recent.any { it.kind == "ok" })
        TaskConsole.changeGoal("再改")
        assertEquals(1, TaskConsole.snapshot().plan.split("（改目标前的方案）").size - 1)
    }
}
