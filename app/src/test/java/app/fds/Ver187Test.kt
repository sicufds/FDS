package app.fds

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver187Test {
    @Test
    fun personalityCanFollowTheAssistant() {
        val a = AiAccounts.Account("com.tencent.mobileqq", true, "QQ")
        assertTrue(a.sameAsMe)
        assertTrue(AiAccounts.profile(a, 5, 0).contains("平时的你"))
        a.voice = "更爱接梗"
        assertTrue(AiAccounts.profile(a, 5, 0).contains("在这里另外：更爱接梗"))
        a.sameAsMe = false
        val own = AiAccounts.profile(a, 5, 0)
        assertFalse(own.contains("平时的你"))
        assertTrue(own.contains("性格和说话方式：更爱接梗"))
        assertFalse(AiAccounts.parse(AiAccounts.toJson(listOf(a))).single().sameAsMe)
        // 老档案：写过性格的照旧，没写的跟助手一致
        assertFalse(AiAccounts.parse("[{\"pkg\":\"x\",\"voice\":\"冷淡\"}]").single().sameAsMe)
        assertTrue(AiAccounts.parse("[{\"pkg\":\"x\"}]").single().sameAsMe)
    }
}
