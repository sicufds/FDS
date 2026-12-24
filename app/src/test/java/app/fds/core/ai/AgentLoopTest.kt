package app.fds.core.ai

import app.fds.core.execution.InMemoryAuditSink
import app.fds.core.execution.RequestCoordinator
import app.fds.core.policy.PolicyEngine
import app.fds.core.policy.StaticCapabilityChecker
import app.fds.core.tool.ToolRegistry
import app.fds.tools.debug.EchoTool
import app.fds.tools.debug.NeedsApprovalTool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Plays back prepared AI replies and remembers what it was sent. */
private class FakeBackend(private val replies: List<JsonObject>) : ChatBackend {
    var calls = 0
    var lastMessages: JsonArray = JsonArray(emptyList())

    override fun complete(messages: JsonArray, tools: JsonArray): JsonObject {
        lastMessages = messages
        val reply = replies[minOf(calls, replies.size - 1)]
        calls++
        return reply
    }
}

private fun toolCallReply(name: String, arguments: String): JsonObject = buildJsonObject {
    put("role", "assistant")
    put("content", "")
    put("tool_calls", buildJsonArray {
        add(buildJsonObject {
            put("id", "call_1")
            put("type", "function")
            put("function", buildJsonObject {
                put("name", name)
                put("arguments", arguments)
            })
        })
    })
}

private fun textReply(text: String): JsonObject = buildJsonObject {
    put("role", "assistant")
    put("content", text)
}

class AgentLoopTest {
    private fun setup(backend: ChatBackend, approve: Boolean): AgentLoop {
        val registry = ToolRegistry().apply {
            register(EchoTool())
            register(NeedsApprovalTool())
        }
        val coordinator = RequestCoordinator(
            registry,
            PolicyEngine(StaticCapabilityChecker(emptySet())),
            InMemoryAuditSink()
        )
        return AgentLoop(registry, coordinator, backend, askApproval = { _, _ -> approve })
    }

    @Test
    fun toolNamesHaveNoDots() {
        assertEquals("device_open_app", AgentLoop.apiName("device.open_app"))
    }

    @Test
    fun runsToolThenReturnsFinalAnswer() {
        val backend = FakeBackend(
            listOf(toolCallReply("debug_echo", "{\"message\":\"hi\"}"), textReply("done"))
        )
        val answer = setup(backend, approve = true).run("say hi")
        assertEquals("done", answer)
        assertEquals(2, backend.calls)
        // The tool result is a JSON string inside a JSON message, so quotes appear escaped.
        val text = backend.lastMessages.toString().replace("\\\"", "\"")
        assertTrue(text.contains("\"echo\":\"hi\""))
    }

    @Test
    fun userDenialIsReportedToTheAi() {
        val backend = FakeBackend(
            listOf(toolCallReply("debug_needs_approval", "{\"note\":\"x\"}"), textReply("ok"))
        )
        val answer = setup(backend, approve = false).run("try it")
        assertEquals("ok", answer)
        assertTrue(backend.lastMessages.toString().contains("denied_by_user"))
    }

    @Test
    fun unknownToolIsRejected() {
        val backend = FakeBackend(listOf(toolCallReply("made_up_tool", "{}"), textReply("ok")))
        setup(backend, approve = true).run("go")
        assertTrue(backend.lastMessages.toString().contains("unknown_tool"))
    }

    // 1.9.192：步数到了问用户。用户同意就再给一轮，但最多续 5 轮（自动批准不能无限烧钱）
    @Test
    fun asksToContinueAtStepLimitButCapsExtensions() {
        val backend = FakeBackend(listOf(toolCallReply("debug_echo", "{\"message\":\"a\"}")))
        val answer = setup(backend, approve = true).run("loop forever")
        assertTrue(answer.contains("不继续"))
        assertEquals(36, backend.calls)
    }

    @Test
    fun stopsAtStepLimitWhenUserSaysNo() {
        val backend = FakeBackend(listOf(toolCallReply("debug_echo", "{\"message\":\"a\"}")))
        val answer = setup(backend, approve = false).run("loop forever")
        assertTrue(answer.contains("不继续"))
        assertEquals(6, backend.calls)
    }
}
