package app.fds

import app.fds.core.ai.AiCheck
import org.junit.Assert.assertTrue
import org.junit.Test

class AiCheckTest {
    @Test
    fun plainLanguageErrors() {
        assertTrue(AiCheck.explain(401, """{"error":{"message":"Incorrect API key"}}""").startsWith("钥匙不对"))
        assertTrue(AiCheck.explain(402, """{"error":{"message":"Insufficient Balance"}}""").startsWith("账户余额不足"))
        assertTrue(AiCheck.explain(400, """{"error":{"message":"Model Not Exist"}}""").startsWith("模型名不对"))
        assertTrue(AiCheck.explain(429, "").startsWith("请求太频繁"))
        assertTrue(AiCheck.explain(503, "oops").startsWith("服务商那边"))
        assertTrue(AiCheck.explain(400, "{}").startsWith("服务商拒绝"))
    }

    @Test
    fun everyListedProviderHasTags() {
        for (id in listOf("deepseek", "kimi", "zhipu", "qwen", "siliconflow", "gemini", "openai", "anthropic")) {
            assertTrue(id, AiCheck.tags(id).isNotEmpty())
        }
    }

    @Test
    fun modelLists() {
        assertTrue(AiCheck.modelsUrl("https://api.deepseek.com/chat/completions", true) == "https://api.deepseek.com/models")
        assertTrue(AiCheck.modelsUrl("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", true) ==
            "https://generativelanguage.googleapis.com/v1beta/openai/models")
        assertTrue(AiCheck.modelsUrl("x", false) == "https://api.anthropic.com/v1/models")
        val ids = AiCheck.parseModelIds("""{"data":[{"id":"models/gemini-x-flash"},{"id":"text-embedding-3"},{"id":"a-chat"}]}""")
        assertTrue(ids.size == 3)
        assertTrue(AiCheck.chatModels(ids) == listOf("a-chat", "gemini-x-flash"))
        assertTrue(AiCheck.parseModelIds("not json").isEmpty())
    }
}
