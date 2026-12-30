package app.fds

import app.fds.tools.files.SpecCards
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Ver1813Test {
    @Test
    fun chatShowsWhatTheUserSaid() {
        val msg = "帮我看看这个" + ChatView.attachNote(listOf("1129-2330_设定.docx", "1129-2331_表.xlsx"))
        val shown = ChatView.userText(msg)
        assertTrue(shown.startsWith("帮我看看这个"))
        assertTrue(shown.contains("📎 设定.docx、表.xlsx"))
        assertFalse(shown.contains("inbox.read"))
        assertEquals("", ChatView.attachNote(emptyList()))
        assertTrue(ChatView.userText("【AI 出门玩】现在是你自己的自由时间").startsWith("（移交的任务"))
        // 长消息完整保留，由对话页折叠显示；用户自己写的方头括号不当成移交任务
        assertEquals(500, ChatView.userText("啊".repeat(500)).length)
        assertEquals("【设计要求】\n第一条", ChatView.userText("【设计要求】\n第一条"))
        assertTrue(ChatView.isProactive("（九条霜月 主动来找你，发了一条消息）"))
        assertFalse(ChatView.isProactive("今天好累"))
    }

    @Test
    fun specCardNamesAreSafe() {
        assertEquals("RW_模组语法", SpecCards.cardName("RW 模组语法.pdf") { false })
        assertEquals("unit-2", SpecCards.cardName("unit.ini") { it == "unit" })
        assertEquals("规范", SpecCards.cardName("...") { false })
    }

    @Test
    fun chatKeepsMoreThanTheContext() {
        val dir = createTempDir()
        val store = ConversationStore(File(dir, "chat.json"))
        var archived = 0
        store.onEvict = { archived++ }
        for (i in 0 until 30) store.add("第$i 句", emptyList(), "好")
        assertEquals(ConversationStore.MAX_TURNS_KEPT, store.size())
        assertEquals(30, store.view().size)
        assertEquals(30, ConversationStore(File(dir, "chat.json")).view().size)
        val before = archived
        store.clear(archive = true)
        assertEquals(before + ConversationStore.MAX_TURNS_KEPT, archived)
        assertEquals(0, store.view().size)
        dir.deleteRecursively()
    }
}
