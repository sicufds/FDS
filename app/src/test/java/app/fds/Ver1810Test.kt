package app.fds

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver1810Test {
    @Test
    fun tellsChatFromTasks() {
        assertTrue(TaskShape.isChat("今天好累啊"))
        assertTrue(TaskShape.isChat("你在干嘛呀"))
        assertTrue(TaskShape.isChat("我考过了！！"))
        assertTrue(TaskShape.isChat("整理了一天文件好累"))
        assertFalse(TaskShape.isChat("帮我打开B站"))
        assertFalse(TaskShape.isChat("帮我设个闹钟，好困"))
        assertFalse(TaskShape.isChat("1. 打开微信\n2. 发消息给妈妈"))
        assertFalse(TaskShape.isChat("【AI 出门玩】现在是你自己的自由时间"))
        assertFalse(TaskShape.isChat("啊".repeat(200)))
        assertTrue(Prompts.CHAT_NOTE_PLAIN.contains("不是任务"))
    }
}
