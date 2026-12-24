package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver199Test {
    @Test
    fun deleteOneTaskKeepsOthers() {
        val log = "11-30 22:40:33  —— 新任务：感觉怎么样\n11-30 22:40:34  AI 回复：好\n" +
            "11-30 22:43:59  —— 新任务：为什么看不见\n11-30 22:44:00  AI 回复：第一行\n第二行\n"
        val left = LogTasks.without(log, "11-30 22:40:33", "感觉怎么样")
        assertFalse(left.contains("感觉怎么样"))
        assertTrue(left.contains("为什么看不见") && left.contains("第二行"))
        assertEquals(1, LogTasks.split(left).size)
    }

    @Test
    fun findsAttachedImages() {
        val task = "感觉怎么样" + ChatView.attachNote(listOf("1130_a.png", "1130_b.rwmod", "1130_c.JPG"))
        assertEquals(listOf("1130_a.png", "1130_c.JPG"), ChatView.attachedImages(task))
        assertTrue(ChatView.attachedImages("你好").isEmpty())
    }
}
