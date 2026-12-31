package app.fds.core.ai

import app.fds.ChatView
import app.fds.ConversationStore
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** 1.9.352：断网和繁忙分开、图直接发给能看图的模型、直接回答带着身份和上文。 */
class RetryTest {
    @Test fun noNetworkGivesUpFastAndIsNotCalledBusy() {
        fun total(e: Exception, working: Boolean = false) = generateSequence(0) { it + 1 }.map { Retry.wait(e, it, working) }.takeWhile { it != null }.sumOf { it!! }
        val off = UnknownHostException("api.deepseek.com"); assertEquals("网络不可用", Retry.why(off)!!.label); assertEquals(4, total(off))
        val busy = IOException("请求太频繁（429）"); assertEquals("服务商繁忙", Retry.why(busy)!!.label); assertEquals(21, total(busy)); assertEquals(41, total(busy, true))
        assertEquals(21, total(IOException("服务商出错（503）"))); assertEquals(2, total(SocketTimeoutException())); assertEquals(0, total(IOException("密钥无效（401）"))); assertNull(Retry.why(null))
    }

    @Test fun picturesGoWithTheRightMessageOnly() {
        assertTrue(Sight.direct("deepseek", "deepseek-flash")); assertFalse(Sight.direct("deepseek", "deepseek-chat")); assertFalse(Sight.direct("custom", "deepseek-flash"))
        fun m(role: String, t: String) = buildJsonObject { put("role", role); put("content", t) }
        val all = JsonArray(listOf(m("system", "规则"), m("user", "看 a.jpg"), m("assistant", "好"), m("user", "【用户补充】快点")))
        val out = DeepSeekBackend.withImages(all, listOf("data:1", "data:2"), "a.jpg")
        assertEquals(listOf(0, 2, 3).map { all[it] }, listOf(0, 2, 3).map { out[it] })
        val parts = out[1].jsonObject["content"]!!.jsonArray; assertEquals("看 a.jpg", parts[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals(listOf("data:1", "data:2"), parts.drop(1).map { it.jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content })
        assertSame(all, DeepSeekBackend.withImages(all, emptyList(), "a.jpg")); assertTrue("找不到那条就放最后一条用户消息", DeepSeekBackend.withImages(all, listOf("data:1"), "没有")[3].jsonObject["content"] is JsonArray)
        assertTrue(ChatView.onlyPictures(listOf("a.jpg", "b.PNG"))); assertFalse(ChatView.onlyPictures(listOf("a.jpg", "b.pdf"))); assertFalse(ChatView.onlyPictures(emptyList()))
    }

    /** 走一遍真正的任务循环：完整方案这条路上，回答要带着身份和上文；断网要说成没连上。 */
    @Test fun directAnswersKnowWhoTheyAre() {
        val seen = ArrayList<JsonArray>(); var fail = false
        val brain = object : ChatBackend { override fun complete(messages: JsonArray, tools: JsonArray): JsonObject { seen.add(messages); if (fail) throw UnknownHostException("x"); return buildJsonObject { put("role", "assistant"); put("content", "嘎嘎") } } }
        val registry = app.fds.core.tool.ToolRegistry(); val events = ArrayList<String>()
        val loop = AgentLoop(registry, app.fds.core.execution.RequestCoordinator(registry, app.fds.core.policy.PolicyEngine(app.fds.core.policy.StaticCapabilityChecker(emptySet())), app.fds.core.execution.InMemoryAuditSink()), brain,
            askApproval = { _, _ -> false }, onEvent = { events.add(it) }, voice = { "【你的身份】露米" }, v3 = true, rolePin = null)
        val before = listOf(buildJsonObject { put("role", "user"); put("content", "我养了鹅") }, buildJsonObject { put("role", "assistant"); put("content", "记住啦") })
        assertEquals("嘎嘎", loop.run("咕咕嘎嘎", before)); val sent = seen.single().toString(); assertTrue(sent, "【你的身份】露米" in sent && "我养了鹅" in sent)
        fail = true; seen.clear(); events.clear(); val t = System.currentTimeMillis(); val r = loop.run("咕咕嘎嘎")
        assertTrue(r, r.startsWith("连接 AI 失败：") && r.endsWith(Retry.NO_NET)); assertEquals(3, seen.size); assertTrue(System.currentTimeMillis() - t < 8_000); assertTrue(events.any { "网络不可用" in it }); assertTrue(events.none { "繁忙" in it })
    }

    @Test fun crashBriefHasNoUserText() {
        val s = app.fds.CrashText.brief(IllegalStateException("我的秘密", IOException("Download/日记.txt")))
        assertTrue(s, "IllegalStateException" in s && "IOException" in s && "RetryTest" in s); assertFalse(s, "秘密" in s || "日记" in s)
    }

    @Test fun oldCutAnswersCountAsFailed() {
        val f = File(Files.createTempDirectory("c").toFile(), "chat.json"); ConversationStore(f).add("咕咕嘎嘎", emptyList(), ConversationStore.CUT + "（Unable to resolve host）。文件未改动，请稍后重试。")
        assertTrue(ConversationStore(f).view().single().failed)
    }
}
