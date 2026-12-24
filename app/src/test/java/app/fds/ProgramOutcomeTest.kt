package app.fds

import app.fds.core.ai.ProgramOutcome
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.9.192 回归：预演程序说「找不到文件夹」时任务不能直接交差。 */
class ProgramOutcomeTest {
    @Test fun notFoundIsFailure() = assertTrue(ProgramOutcome.looksFailed("找不到文件夹: MyDocuments/语料\nMyDocuments 下现有: ['a']"))
    @Test fun tracebackIsFailure() = assertTrue(ProgramOutcome.looksFailed("Traceback (most recent call last):"))
    @Test fun normalSummaryIsNot() = assertFalse(ProgramOutcome.looksFailed("共 12 个文件，都已经整理好，不用改动"))
}
