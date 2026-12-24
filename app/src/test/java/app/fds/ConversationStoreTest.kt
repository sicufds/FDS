package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ConversationStoreTest {
    private fun tempFile(): File {
        val f = File.createTempFile("fds-conv", ".json")
        f.delete()
        f.deleteOnExit()
        return f
    }

    @Test
    fun remembersTurnsAndSurvivesRestart() {
        val file = tempFile()
        val store = ConversationStore(file) { 1_000L }
        store.add("点设置", listOf("screen.tap 成功"), "好了")
        val again = ConversationStore(file) { 2_000L }
        val messages = again.history()
        assertEquals(2, messages.size)
        assertTrue(messages[1].toString().contains("screen.tap 成功"))
        assertTrue(messages[1].toString().contains("好了"))
    }

    @Test
    fun sensitiveAnswerIsShownButNeitherSavedNorSentToTheModel() {
        val file = tempFile()
        val store = ConversationStore(file) { 1_000L }
        store.add("有什么通知", emptyList(), "没有保存", shown = "synthetic body")
        // 用户当场要看得到回答
        assertEquals("synthetic body", store.view().last().answer)
        assertEquals("有什么通知", store.view().last().task)
        assertTrue(store.history().none { it.toString().contains("synthetic body") })
        for (f in file.parentFile!!.listFiles()!!.filter { it.name.startsWith(file.nameWithoutExtension) })
            assertTrue(f.name, !f.readText().contains("synthetic body"))
        assertEquals("没有保存", ConversationStore(file) { 2_000L }.view().last().answer)
    }

    @Test
    fun keepsTalkingAfterLongSilence() {
        var now = 0L
        val store = ConversationStore(tempFile()) { now }
        store.add("a", emptyList(), "b")
        now = ConversationStore.IDLE_RESET_MS + 1
        assertEquals(2, store.history().size)
        assertEquals(1, store.size())
    }

    @Test
    fun clearForgetsEverything() {
        val store = ConversationStore(tempFile()) { 1L }
        store.add("a", emptyList(), "b")
        store.clear()
        assertEquals(0, store.history().size)
    }

    @Test
    fun sendsAtMostTheNewestTurns() {
        val store = ConversationStore(tempFile()) { 1L }
        for (i in 1..20) store.add("task$i", emptyList(), "answer$i")
        val messages = store.history()
        assertEquals(ConversationStore.MAX_TURNS_SENT * 2, messages.size)
        assertTrue(messages.last().toString().contains("answer20"))
    }
}
