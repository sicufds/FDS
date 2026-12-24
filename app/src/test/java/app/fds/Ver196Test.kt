package app.fds

import app.fds.tools.ext.ExtMore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver196Test {
    @Test
    fun genRequestAndReply() {
        assertTrue(ExtMore.genBody("Kwai-Kolors/Kolors", "猫", "1024x1024").contains("b64_json"))
        assertFalse(ExtMore.genBody("gpt-image-1", "猫", "1024x1024").contains("response_format"))
        assertEquals("QUJD", ExtMore.genParse("{\"data\":[{\"b64_json\":\"QUJD\"}]}").first)
        assertEquals("https://x/y.png", ExtMore.genParse("{\"images\":[{\"url\":\"https://x/y.png\"}]}").second)
        assertNotNull(ExtMore.genParse("{\"error\":{\"message\":\"no money\"}}").third)
        assertEquals("1024x1024", ExtMore.size("big"))
        assertEquals("768x1024", ExtMore.size("768x1024"))
        assertTrue(app.fds.core.policy.ToolConsent.each("image.gen"))
    }
}
