package app.fds

import app.fds.tools.device.AiAppReply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiAppReplyTest {
    @Test
    fun takesEverythingAfterOurMessage() {
        val after = listOf("今天", "写一段30秒手机宣传片文案", "好的，这是文案：", "第一幕 清晨", "复制", "重新生成", "内容由AI生成，仅供参考")
        val r = AiAppReply.extract(listOf("今天"), after, "写一段30秒手机宣传片文案")
        assertEquals(listOf("好的，这是文案：", "第一幕 清晨"), r)
    }

    @Test
    fun fallsBackToNewTextWhenMessageNotVisible() {
        val before = listOf("历史消息", "你好")
        val after = listOf("历史消息", "你好", "新的回复", "复制")
        assertEquals(listOf("新的回复"), AiAppReply.extract(before, after, "很长很长的任务描述已经滚出屏幕"))
    }

    @Test
    fun detectsGeneratingAndLogin() {
        assertTrue(AiAppReply.isGenerating(listOf("你好", "停止")))
        assertTrue(AiAppReply.isGenerating(listOf("正在思考")))
        assertFalse(AiAppReply.isGenerating(listOf("这是一段正常的文字，里面提到停止这个词但是很长很长很长很长")))
        assertNotNull(AiAppReply.needsUser(listOf("请先登录")))
        assertNull(AiAppReply.needsUser(listOf("你好")))
    }
}
