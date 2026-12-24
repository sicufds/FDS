package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskPresentationTest {
    @Test fun resultPreviewKeepsPlainResult() {
        assertEquals("文件已生成。 可在我的文件中查看。", LogTasks.userPreview("文件已生成。\n可在我的文件中查看。"))
    }

    @Test fun resultPreviewDoesNotExposeRawToolJson() {
        val raw = "任务未完成。\n执行结果：{\"ok\":true,\"data\":{\"raw\":\"details\"}}"
        val preview = LogTasks.userPreview(raw)
        assertEquals("任务未完成。", preview)
        assertFalse(preview.contains("raw"))
        // 展开详情和导出仍保留原始数据。
        val task = LogTasks.Task("测试", listOf(LogTasks.Entry("12-20 12:00:00", "AI 回复：" + raw)))
        assertTrue(LogTasks.export(task).contains("\"raw\""))
    }

    @Test fun resultPreviewHandlesEmptyAndStructuredResult() {
        assertEquals("", LogTasks.userPreview("  "))
        assertEquals("结果包含技术详情，展开查看", LogTasks.userPreview("{\"ok\":true}"))
        assertEquals(160, LogTasks.userPreview("字".repeat(220)).length)
    }
}
