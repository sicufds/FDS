package app.fds

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkflowsTest {
    @Test fun splitStripsNumbers() {
        assertEquals(listOf("查天气", "查日程", "发通知"), Workflows.splitSteps("1. 查天气\n2、查日程\n- 发通知"))
    }
    /** 每行一步：分号不拆，多出来的也不悄悄丢掉（由保存的地方提示）。 */
    @Test fun oneLineIsOneStep() {
        assertEquals(listOf("打开甲；看一眼; 关掉"), Workflows.splitSteps("打开甲；看一眼; 关掉"))
        assertEquals(31, Workflows.splitSteps((1..31).joinToString("\n") { "第 $it 步" }).size)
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
        // 认不出的结果不算做完，保留原来的
        for (x in listOf("weird", "fail", "unknown", "")) assertEquals("failed", WorkflowRuns.withStep(WorkflowRuns.withStep(r, 1, "failed", ""), 1, x, "").steps[0].status)
    }

    /** 乙被拒绝时不能动甲的记录；定时任务和前台任务互不覆盖。 */
    @Test fun oneRunIsNotOverwrittenByAnother() {
        assertEquals(false, WorkflowRuns.mayReplace(true, "run:3", "sched")); assertEquals(false, WorkflowRuns.mayReplace(true, "sched", "run:4")); assertEquals(false, WorkflowRuns.mayReplace(true, "run:3", "ext"))
        assertEquals(true, WorkflowRuns.mayReplace(true, "run:3", "run:4")); assertEquals(true, WorkflowRuns.mayReplace(true, "ext", "run:4")); assertEquals(true, WorkflowRuns.mayReplace(false, "sched", "run:4"))
    }

    @Test fun unreportedStepsAreNeverCalledDone() {
        val r = WorkflowRuns.withStep(WorkflowRuns.newRun(w, 1L), 1, "failed", "")
        val ok = WorkflowRuns.completed(r, " 汇总 ", true, 5L)
        assertEquals(listOf("failed", "unknown", "unknown"), ok.steps.map { it.status })
        assertEquals(false, ok.ok)
        assertEquals("未全部完成（1 步失败，2 步未报告结果）", WorkflowRuns.state(ok))
        assertEquals(listOf(2, 3), WorkflowRuns.open(r))
        val all = (1..3).fold(WorkflowRuns.newRun(w, 1L)) { x, i -> WorkflowRuns.withStep(x, i, "done", "") }
        assertEquals("已完成", WorkflowRuns.state(WorkflowRuns.completed(all, "s", true, 5L)))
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
        assertEquals(true, WorkflowRuns.isFailureAnswer("发生错误，已停止"))
        assertEquals(false, WorkflowRuns.isFailureAnswer("今天晴，15 度。"))
    }

    @Test fun everyWayOfNotFinishingIsAFailure() {
        for (s in listOf("已停止。已完成的步骤已保留，发送「继续」可从断点恢复。", "已停止：这个智能体的权限刚刚变了", "本次未完成：无法连接 AI 服务", "已执行 20 步，您选择不继续或未回答。",
            "已执行较长时间，您选择不继续或未回答。", "已完成 3 条，随后停止：用户已停止（已完成的部分可撤回）。", "已取消：本条内容含敏感词", Lines.dress("连接 AI 失败：连不上网"), Lines.dress("连接 AI 失败：余额不足"), Lines.dress("已停止"), Lines.noKey()))
            assertEquals(s, true, WorkflowRuns.isFailureAnswer(s))
        for (s in listOf("已停止音乐播放，闹钟也关了。", "做了 3 条总结，都存好了。", "这次整理了 12 个文件。")) assertEquals(s, false, WorkflowRuns.isFailureAnswer(s))
    }
}
