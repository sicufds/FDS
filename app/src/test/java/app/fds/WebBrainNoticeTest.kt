package app.fds

import app.fds.webai.WebBrainBackend
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebBrainNoticeTest {
    @Test fun stopAndErrorRepliesAreNotices() {
        assertTrue(WebBrainBackend.isNotice("已停止"))
        assertTrue(WebBrainBackend.isNotice(" 发生错误，已停止 "))
        assertTrue(WebBrainBackend.isNotice("连接 AI 失败：超时"))
        assertTrue(WebBrainBackend.isNotice(""))
    }

    @Test fun normalRepliesAreKept() {
        assertFalse(WebBrainBackend.isNotice("好的，我已经把文件整理好了"))
        assertFalse(WebBrainBackend.isNotice("任务已停止的原因是网络"))
    }
}
