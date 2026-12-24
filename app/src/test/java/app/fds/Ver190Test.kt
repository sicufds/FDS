package app.fds

import app.fds.tools.ext.ExtModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver190Test {
    @Test
    fun visionRequestAndAnswer() {
        assertEquals("https://x.com/v1/chat/completions", ExtModels.chatUrl("https://x.com/v1/"))
        assertEquals("https://x.com/v1/chat/completions", ExtModels.chatUrl("https://x.com/v1/chat/completions"))
        val b = ExtModels.body("qwen-vl-max", "乱不乱", "QUJD")
        assertTrue(b.contains("qwen-vl-max") && b.contains("image_url") && b.contains("data:image/jpeg;base64,QUJD"))
        assertEquals("有重叠", ExtModels.answer("{\"choices\":[{\"message\":{\"content\":\"有重叠\"}}]}"))
        assertTrue(ExtModels.answer("{\"error\":{\"message\":\"bad key\"}}").contains("bad key"))
        assertTrue(ExtModels.answer("oops").startsWith("看图模型返回"))
        assertTrue(app.fds.core.policy.ToolConsent.each("vision.look"))
    }
}
