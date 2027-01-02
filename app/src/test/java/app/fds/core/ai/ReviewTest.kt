package app.fds.core.ai

import app.fds.ConversationStore
import app.fds.Lines
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** 1.9.365：服务商的安全审核没通过，要说清楚，不当成连接失败，也不重复发送。 */
class ReviewTest {
    private val ask = buildJsonArray { add(buildJsonObject { put("role", "user"); put("content", "你好") }) }
    private val none = JsonArray(emptyList())
    private val blocked = """{"error":{"message":"Content Exists Risk (request_id: b8155e9c)","type":"invalid_request_error"}}"""

    /** 假的服务商：按顺序给出回答，记下收到的请求。 */
    private fun serve(vararg replies: Triple<Int, String, String>, test: (String, List<JsonObject>) -> Unit) {
        val seen = java.util.Collections.synchronizedList(ArrayList<JsonObject>()); val s = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val t = kotlin.concurrent.thread { try { while (true) s.accept().use { c ->
            val i = c.getInputStream().buffered(); val head = StringBuilder(); while (!head.endsWith("\r\n\r\n")) head.append(i.read().toChar())
            val size = Regex("(?i)content-length: *(\\d+)").find(head)!!.groupValues[1].toInt(); val n = seen.size; seen.add(Json.parseToJsonElement(i.readNBytes(size).decodeToString()).jsonObject)
            val (code, type, text) = replies[minOf(n, replies.size - 1)]; val b = text.toByteArray()
            c.getOutputStream().run { write("HTTP/1.1 $code X\r\nContent-Type: $type\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush() }
        } } catch (_: java.net.SocketException) { } }
        try { test("http://127.0.0.1:${s.localPort}/", seen) } finally { s.close(); t.join(2000) }
    }
    private fun refused(block: () -> Unit): String = try { block(); throw AssertionError("应当被拒绝") } catch (e: Review.Refused) { e.message!! }

    @Test fun aRefusedMessageIsSentOnceAndExplained() = serve(Triple(400, "application/json", blocked)) { url, seen ->
        assertEquals(Review.ASKED, refused { DeepSeekBackend("k", "deepseek-flash", url).complete(ask, none) }); assertEquals(1, seen.size)
        assertEquals("low", seen[0]["safety_check"]!!.jsonObject["level"]!!.jsonPrimitive.content)
        assertEquals(Review.ASKED, refused { AnthropicBackend("k", "m", url).complete(ask, none) }); assertEquals(2, seen.size)
    }

    @Test fun aWithdrawnAnswerIsNotKept() {
        val openAi = "data: {\"choices\":[{\"delta\":{\"content\":\"前半段\"}}]}\n\ndata: {\"choices\":[{\"delta\":{},\"finish_reason\":\"content_filter\"}]}\n\ndata: [DONE]\n\n"
        serve(Triple(200, "text/event-stream", openAi)) { url, _ -> assertEquals(Review.ANSWERED, refused { DeepSeekBackend("k", "m", url).complete(ask, none) }); assertFalse(app.fds.TaskConsole.snapshot().partial.contains("前半段")) }
        val claude = "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"refusal\"}}\n\n"
        serve(Triple(200, "text/event-stream", claude)) { url, _ -> assertEquals(Review.ANSWERED, refused { AnthropicBackend("k", "m", url).complete(ask, none) }) }
    }

    @Test fun onlyDeepSeekGetsTheLevelAndItCanBeDropped() {
        val ok = """{"choices":[{"message":{"role":"assistant","content":"好"},"finish_reason":"stop"}]}"""
        serve(Triple(200, "application/json", ok)) { url, seen -> assertEquals("好", DeepSeekBackend("k", "m", url, sendThinkingOff = false).complete(ask, none)["content"]!!.jsonPrimitive.content); assertTrue(seen.none { "safety_check" in it }) }
        val bad = Triple(400, "application/json", """{"error":{"message":"unknown field safety_check"}}""")
        serve(bad, bad, Triple(200, "application/json", ok)) { url, seen -> assertEquals("好", DeepSeekBackend("k", "m", url).complete(ask, none)["content"]!!.jsonPrimitive.content); assertFalse("safety_check" in seen.last()) }
    }

    @Test fun otherErrorsStayAsTheyWere() {
        assertFalse(Review.hit(400, "model not found")); assertFalse(Review.hit(500, "Content Exists Risk")); assertFalse(Review.ended("stop")); assertFalse(Review.ended(null)); assertFalse(Review.isOne("连接 AI 失败：API Key 无效（401）"))
    }

    @Test fun theUserSeesTheReasonNotAConnectionFailure() {
        for (m in listOf(Review.ASKED, Review.ANSWERED)) {
            val shown = Lines.dress("连接 AI 失败：$m"); assertEquals(m, shown); assertFalse("连接失败" in shown || "{" in shown || "400" in shown)
            assertTrue(Lines.isTrouble(shown)); assertTrue(app.fds.WorkflowRuns.isFailureAnswer(shown)); assertNull(Retry.wait(Review.Refused(m), 0))
            assertFalse(app.fds.ProblemKind.account(shown)); assertFalse(app.fds.ProblemKind.permission(shown)); assertTrue(ConversationStore.cut("本次未完成：$m"))
            assertTrue(app.fds.failureHelp("连接 AI 失败：$m", null)!!.first.contains("安全审核"))
        }
    }
}
