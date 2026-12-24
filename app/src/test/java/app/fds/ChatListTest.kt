package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatListTest {
    @Test fun recentFirstThenOriginalOrder() {
        val rows = listOf(
            ChatList.Row("a", "A", "", null, ""), ChatList.Row("b", "B", "", 100, ""),
            ChatList.Row("c", "C", "", 300, ""), ChatList.Row("d", "D", "", null, ""))
        assertEquals(listOf("c", "b", "a", "d"), ChatList.sort(rows).map { it.id })
    }

    @Test fun previewStripsMarkdownAndEmpty() {
        assertEquals("还没聊过", ChatList.preview(null))
        assertEquals("结果 好了", ChatList.preview("**结果**\n好了"))
    }

    @Test fun optionsBecomeFixedText() {
        val t = Options.text(0, 0, 1)
        assertTrue(t.contains("正式") && t.contains("简短") && t.contains("user.ask"))
        assertEquals(Options.text(2, 2, 2), Options.text(9, 9, 9))
    }
}
