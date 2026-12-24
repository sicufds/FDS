package app.fds

import app.fds.webai.WebAiSignals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebAiSignalsTest {
    @Test
    fun detectsLimitMessages() {
        assertTrue(WebAiSignals.looksLikeLimit("您今天的使用次数已达上限，请明天再来"))
        assertTrue(WebAiSignals.looksLikeLimit("You've reached your message limit. Try again later."))
        assertTrue(WebAiSignals.looksLikeLimit("请求过于频繁，请稍后再试"))
    }

    @Test
    fun ignoresNormalAndLongText() {
        assertFalse(WebAiSignals.looksLikeLimit("好的，已经帮你打开计算器了。"))
        assertFalse(WebAiSignals.looksLikeLimit("连通"))
        assertFalse(WebAiSignals.looksLikeLimit("速率限制是指……".repeat(60) + "rate limit"))
    }
}
