package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GptChanTest {
    @Test
    fun onlyOpenAiCloudActivates() {
        assertTrue(GptChan.isActive("openai", "cloud"))
        assertTrue(GptChan.isActive("openai", null))
        assertFalse(GptChan.isActive("openai", "local"))
        assertFalse(GptChan.isActive("deepseek", "cloud"))
        assertFalse(GptChan.isActive(null, "cloud"))
        assertTrue(GptChan.isActive("deepseek", "web", "chatgpt"))
        assertFalse(GptChan.isActive("openai", "web", "deepseek"))
    }

    @Test
    fun everyLumiStateHasASprite() {
        for (s in LumiImages.STATES) assertTrue(s, GptChan.spriteKey(s) in GptChan.OWN)
        assertEquals("sleepy", GptChan.spriteKey("sleepy"))
        assertEquals("shy", GptChan.spriteKey("blush"))
        assertEquals("idle", GptChan.spriteKey("unknown"))
    }

    @Test
    fun styleSwapsAppearanceButWritesNoAgeOrHeight() {
        val st = PersonaStore.defaultStyleFor(GptChan.NAME)
        assertTrue(st.contains("银白色长发"))
        assertFalse(st.contains("162"))
        assertFalse(st.contains("主人"))
    }
}
