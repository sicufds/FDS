package app.fds

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver1910Test {
    @Test
    fun fastChatOnlyForChat() {
        assertTrue(TaskShape.fastChat("感觉怎么样", false))
        assertTrue(TaskShape.fastChat("为什么 deepseek app 可以看见，但是 api 不行呢", false))
        assertFalse(TaskShape.fastChat("帮我打开计算器算一下", false))
        assertFalse(TaskShape.fastChat("感觉怎么样" + ChatView.attachNote(listOf("a.png")), false))
        assertFalse(TaskShape.fastChat("你好", true))
        assertTrue("web.search" in TaskShape.CHAT_TOOLS && "screen.tap" !in TaskShape.CHAT_TOOLS)
    }
}
