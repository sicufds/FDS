package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckpointTest {
    @Test fun stepsAreCountedAndCapped() {
        var cp = Checkpoint.begin("整理文件", 1L)
        for (i in 1..40) cp = Checkpoint.addStep(cp, "第$i 步 → 成功")
        assertEquals(40, cp.count)
        assertEquals(Checkpoint.KEEP, cp.steps.size)
        assertEquals("第40 步 → 成功", cp.steps.last())
    }

    @Test fun sideEffectsAreFlagged() {
        var cp = Checkpoint.begin("g", 1L)
        cp = Checkpoint.addStep(cp, "点击「新对话」 → 成功")
        cp = Checkpoint.addStep(cp, "点击「发送」 → 成功")
        cp = Checkpoint.addStep(cp, "保存图片到相册 → 成功")
        assertEquals(2, Checkpoint.sideEffects(cp).size)
    }

    @Test fun resumePromptCarriesGoalStepsAndWarning() {
        var cp = Checkpoint.begin("用豆包生成一张图", 1L)
        cp = Checkpoint.addStep(cp, "点击「发送」 → 成功")
        val p = Checkpoint.resumePrompt(cp)
        assertTrue(p.startsWith(Checkpoint.RESUME_TAG))
        assertTrue(p.contains("用豆包生成一张图"))
        assertTrue(p.contains("第 1 步"))
        assertTrue(p.contains("不要重复"))
        assertTrue(p.contains("先看一下现在手机停在哪"))
    }

    @Test fun noWarningWithoutSideEffects() {
        val cp = Checkpoint.addStep(Checkpoint.begin("g", 1L), "点击「新对话」 → 成功")
        assertFalse(Checkpoint.resumePrompt(cp).contains("不要重复"))
    }

    @Test fun jsonRoundTripPausedAndStale() {
        val cp = Checkpoint.withPaused(Checkpoint.addStep(Checkpoint.begin("g", 5L), "a → 成功"), true)
        assertEquals(cp, Checkpoint.parse(Checkpoint.toJson(cp)))
        assertFalse(Checkpoint.isStale(cp, 6L))
        assertTrue(Checkpoint.isStale(cp, 5L + 4L * 24 * 3600 * 1000))
    }

    @Test fun relayPromptNamesBothAisAndKeepsRecordedProgress() {
        var cp = Checkpoint.begin("用豆包生成一张图", 1L, "DeepSeek")
        cp = Checkpoint.addStep(cp, "点击「发送」 → 成功")
        cp = Checkpoint.withWhy(cp, "连接 AI 失败：额度不足")
        val p = Checkpoint.resumePrompt(cp, "Kimi")
        assertTrue(p.startsWith(Checkpoint.RESUME_TAG))
        assertTrue(p.contains("任务接力"))
        assertTrue(p.contains("DeepSeek"))
        assertTrue(p.contains("额度不足"))
        assertTrue(p.contains("Kimi"))
        assertTrue(p.contains("不要重复"))
    }

    @Test fun byAndWhySurviveJsonAndOldRecordsStillParse() {
        val cp = Checkpoint.withWhy(Checkpoint.begin("g", 5L, "本地模型"), "出错")
        assertEquals(cp, Checkpoint.parse(Checkpoint.toJson(cp)))
        val old = Checkpoint.parse("{\"goal\":\"g\",\"start\":1,\"count\":0,\"paused\":false,\"steps\":[]}")
        assertEquals("", old!!.by)
        assertEquals("X", Checkpoint.withBy(old, "X").by)
    }

    @Test fun withGoalReplacesGoalOnly() {
        val cp = Checkpoint.addStep(Checkpoint.begin("旧", 1L, "X"), "做了A → 成功")
        val n = Checkpoint.withGoal(cp, "新")
        assertEquals("新", n.goal)
        assertEquals(cp.steps, n.steps)
        assertEquals("X", n.by)
    }
}
