package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonaGuardTest {
    @Test
    fun removesAiBoilerplate() {
        assertEquals("我帮你查了。", PersonaGuard.fix("作为一个AI语言模型，我帮你查了。", "露米"))
        assertFalse(PersonaGuard.fix("作为AI助手，好的", "露米").contains("作为"))
    }

    @Test
    fun followsCustomName() {
        val out = PersonaGuard.fix("我是 Lumi（露米），交给我吧", "小星")
        assertTrue(out.contains("小星"))
        assertFalse(out.contains("露米"))
    }

    @Test
    fun keepsDefaultNameAndEmotionTag() {
        assertEquals("[开心]我是露米", PersonaGuard.fix("[开心]我是露米", "露米"))
    }

    @Test
    fun keepsOnlyOneHeart() {
        val out = PersonaGuard.fix("好的♡真棒♡完成♡", "露米")
        assertEquals(1, out.count { it == '♡' })
    }

    @Test
    fun emptyIsSafe() {
        assertEquals("", PersonaGuard.fix("", "露米"))
    }
}
