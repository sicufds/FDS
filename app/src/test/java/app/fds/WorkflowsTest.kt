package app.fds

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkflowsTest {
    @Test fun splitStripsNumbers() {
        assertEquals(listOf("查天气", "查日程", "发通知"), Workflows.splitSteps("1. 查天气\n2、查日程\n- 发通知"))
    }
    @Test fun roundTrip() {
        val l = listOf(Workflow("a", listOf("x", "y"), 7, 30, 3))
        assertEquals(l, Workflows.parse(Workflows.toJson(l)))
    }
    @Test fun promptNumbered() {
        assertEquals(true, Workflows.toPrompt(Workflow("a", listOf("x", "y"))).contains("2. y"))
    }
}

class WorkflowRunsTest {
    private val w = Workflow("a", listOf("x", "y", "z"))

    @Test fun stepUpdatesAndIgnoresBadIndex() {
        val r = WorkflowRuns.newRun(w, 1L)
        val r2 = WorkflowRuns.withStep(r, 2, "done", "ok")
        assertEquals("done", r2.steps[1].status)
        assertEquals("ok", r2.steps[1].note)
        assertEquals(r, WorkflowRuns.withStep(r, 9, "done", ""))
        assertEquals("done", WorkflowRuns.withStep(r, 1, "weird", "").steps[0].status)
    }

    @Test fun completeMarksRemainingDoneOrSkipped() {
        val r = WorkflowRuns.withStep(WorkflowRuns.newRun(w, 1L), 1, "failed", "")
        val ok = WorkflowRuns.completed(r, " 汇总 ", true, 5L)
        assertEquals(listOf("failed", "done", "done"), ok.steps.map { it.status })
        assertEquals("汇总", ok.summary)
        assertEquals(true, ok.finished)
        val bad = WorkflowRuns.completed(r, "已停止", false, 5L)
        assertEquals(listOf("failed", "skipped", "skipped"), bad.steps.map { it.status })
    }

    @Test fun jsonRoundTrip() {
        val r = WorkflowRuns.completed(WorkflowRuns.withStep(WorkflowRuns.newRun(w, 1L), 1, "done", "n"), "s", true, 9L)
        assertEquals(r, WorkflowRuns.parse(WorkflowRuns.toJson(r)))
    }

    @Test fun reportAndFileName() {
        val r = WorkflowRuns.completed(WorkflowRuns.withStep(WorkflowRuns.newRun(w, 1L), 1, "done", "好"), "今天晴", true, 9L)
        val t = WorkflowRuns.reportText(r, "2026-11-18 12:00")
        assertEquals(true, t.contains("《a》工作流结果"))
        assertEquals(true, t.contains("1. ✅ x — 好"))
        assertEquals(true, t.contains("今天晴"))
        assertEquals("早报_每天_20261118_0700.txt", WorkflowRuns.safeFileName("早报/每天", "20261118_0700"))
        assertEquals("工作流_s.txt", WorkflowRuns.safeFileName("///", "s"))
    }

    @Test fun failureAnswers() {
        assertEquals(true, WorkflowRuns.isFailureAnswer("已停止"))
        assertEquals(true, WorkflowRuns.isFailureAnswer("出错了，已停止"))
        assertEquals(false, WorkflowRuns.isFailureAnswer("今天晴，15 度。"))
    }
}
