package app.fds

import app.fds.team.Board
import app.fds.team.Stage
import app.fds.team.TaskBoardLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskBoardTest {
    private val board = Board(
        "整理下载文件夹",
        listOf(Stage("执行", "DeepSeek", "done", "3 步")),
        listOf("列出文件 → 成功", "移动文件 → 成功"),
        "已经整理好了"
    )

    @Test fun jsonRoundTrip() {
        val b = TaskBoardLogic.withStage(board, Stage("润色", "Kimi", "done", "已整理")).copy(final = "最终版")
        assertEquals(b, TaskBoardLogic.parse(TaskBoardLogic.toJson(b)))
    }

    @Test fun withStageReplacesSameRole() {
        val b = TaskBoardLogic.withStage(board, Stage("执行", "Kimi", "failed", "断了"))
        assertEquals(1, b.stages.size)
        assertEquals("failed", b.stages[0].status)
    }

    @Test fun polishPromptHasGoalStepsAndDraftOnly() {
        val p = TaskBoardLogic.polishPrompt(board)
        assertTrue(p.contains("整理下载文件夹"))
        assertTrue(p.contains("1. 列出文件"))
        assertTrue(p.contains("已经整理好了"))
    }

    @Test fun usableRejectsEmptyErrorsAndTooShort() {
        assertFalse(TaskBoardLogic.usable("原回复", ""))
        assertFalse(TaskBoardLogic.usable("原回复", "连接 AI 失败：超时"))
        assertFalse(TaskBoardLogic.usable("x".repeat(200), "好"))
        assertTrue(TaskBoardLogic.usable("已经整理好了", "已经整理好了，共移动 2 个文件。"))
    }

    @Test fun badJsonGivesNull() {
        assertEquals(null, TaskBoardLogic.parse("不是json"))
        assertNotNull(TaskBoardLogic.parse("{\"goal\":\"g\"}"))
    }

    @Test fun researchOnlyWhenTaskLooksLikeLookup() {
        assertTrue(TaskBoardLogic.needsResearch("帮我查一下最新的手机价格"))
        assertFalse(TaskBoardLogic.needsResearch("打开设置，把亮度调到最低"))
        assertFalse(TaskBoardLogic.needsResearch("检查一下电池"))
    }

    @Test fun researchResultUsability() {
        assertFalse(TaskBoardLogic.usableResearch(""))
        assertFalse(TaskBoardLogic.usableResearch("连接 AI 失败：超时，请稍后重试一下吧谢谢"))
        assertFalse(TaskBoardLogic.usableResearch("没查到"))
        assertTrue(TaskBoardLogic.usableResearch("1. 某手机现价 3999 元（某商城）\n2. 上月降价 200 元（某资讯站）"))
    }

    @Test fun noteIsAppendedOnlyWhenPresent() {
        assertEquals("S", TaskBoardLogic.withNote("S", "  "))
        assertTrue(TaskBoardLogic.withNote("S", "多用表格").contains("多用表格"))
    }

    @Test fun parsePlanReadsJsonAndRespectsEnabledRoles() {
        val t = "好的：{\"research\":\"最新价格\",\"polish\":true}"
        val both = TaskBoardLogic.parsePlan(t, true, true)!!
        assertEquals("最新价格", both.research)
        assertTrue(both.polish)
        val noResearchRole = TaskBoardLogic.parsePlan(t, false, true)!!
        assertEquals("", noResearchRole.research)
        val noPolishRole = TaskBoardLogic.parsePlan(t, true, false)!!
        assertFalse(noPolishRole.polish)
    }

    @Test fun parsePlanRejectsBadText() {
        assertEquals(null, TaskBoardLogic.parsePlan("不需要", true, true))
        assertEquals(null, TaskBoardLogic.parsePlan("{\"research\":\"\"}", true, true))
        assertEquals(null, TaskBoardLogic.parsePlan("{坏的}", true, true))
    }

    @Test fun planLineShowsSkips() {
        val line = TaskBoardLogic.planLine(TaskBoardLogic.TeamPlan("", false), true, true)
        assertTrue(line.contains("研究（跳过）"))
        assertTrue(line.contains("润色（跳过）"))
        assertTrue(line.contains("执行"))
    }

    @Test fun researchAndPolishDecisionSurviveForResume() {
        val b = board.copy(research = "1. 某手机现价 3999 元", polish = "no")
        val back = TaskBoardLogic.parse(TaskBoardLogic.toJson(b))!!
        assertEquals("1. 某手机现价 3999 元", back.research)
        assertEquals("no", back.polish)
        val old = TaskBoardLogic.parse("{\"goal\":\"g\"}")!!
        assertEquals("", old.research)
        assertEquals("", old.polish)
    }
}
