package app.fds

import app.fds.tools.ext.isEcho
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebEchoTest {
    private val q = "你是一个开源安卓 App 的发布顾问，请唱反调。FDS：给任何 AI 一套在安卓手机上办事的工具，请用不超过 350 字回答。"

    @Test fun questionReturnedAsAnswerIsEcho() {
        assertTrue(isEcho(q, q))
        assertTrue(isEcho(q, " " + q.replace("，", "， ") + "\n"))
    }

    @Test fun realAnswerIsNotEcho() {
        assertFalse(isEcho(q, "1）主打“办错了能撤回”，避免夸“全自动”。2）开头录屏演示撤回。"))
    }
}
