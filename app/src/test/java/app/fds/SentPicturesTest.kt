package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SentPicturesTest {
    private fun msg(text: String, vararg n: String) = text + ChatView.attachNote(n.toList())

    /** 图片已经显示出来，就不再写文件名；没显示的照旧写。 */
    @Test fun shownPicturesAreNotNamedAgain() {
        assertEquals("", ChatView.userText(msg(ChatView.PICTURES, "1231_a.png"), setOf("1231_a.png")))
        assertEquals("看这个", ChatView.userText(msg("看这个", "1231_a.png"), setOf("1231_a.png")))
        assertEquals("看这个\n📎 b.pdf", ChatView.userText(msg("看这个", "1231_a.png", "1231_b.pdf"), setOf("1231_a.png")))
        assertEquals("（发来图片）\n📎 a.png", ChatView.userText(msg(ChatView.PICTURES, "1231_a.png")))
    }
    @Test fun bigPhotosAreReduced() { assertEquals(1, SentPictures.sample(800, 600, 720)); assertEquals(8, SentPictures.sample(8000, 6000, 720)) }

    /** 断网只说一遍，仍能认出是连接问题（用来显示「重新发送」）。 */
    @Test fun offlineIsSaidOnce() {
        val a = Lines.dress("连接 AI 失败：" + app.fds.core.ai.Retry.NO_NET)
        assertTrue(Lines.isTrouble(a)); assertEquals(1, Regex("网络不可用").findAll(a).count()); assertTrue("原因" !in a)
    }
}
