package app.fds.qqarchive

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Only in-memory frames, no Android services, network or real messages. */
class PersonalSessionTest {
    private val owner = "7654321"
    private val peer = "2345678"
    private val endpoint = "ws://127.0.0.1:8088/onebot"

    private inner class Fixture(history: Boolean = false, send: Boolean = false, group: Boolean = false) {
        val frames = mutableListOf<JSONObject>()
        val written = mutableListOf<Pair<String, Boolean>>()
        val claims = mutableListOf<Pair<UUID, String>>()
        var acceptClaim = true
        var now = 100L
        var state = InboxState()
        val session = PersonalSession(
            PersonalBinding(owner, peer, group, endpoint, history, send),
            transport = { frames.add(JSONObject(it)) },
            write = { rows, fromHistory ->
                val report = PersonalChannel.Report(false)
                for (e in rows) {
                    if (written.any { it.first == e.id }) {
                        report.duplicate++
                    } else {
                        written.add(e.id to fromHistory)
                        report.added++
                        if (e.author == owner) report.own++
                    }
                }
                report
            },
            submit = { id, text, sendNow ->
                claims.add(id to text)
                if (acceptClaim) {
                    sendNow.run()
                    PersonalChannel.Result.ACCEPTED
                } else PersonalChannel.Result.ALREADY_CLAIMED
            },
            clock = { now },
            publish = { state = it }
        )

        val actions get() = frames.map { it.getString("action") }
        val echo: String get() = frames.last().getString("echo")
        fun answer(data: JSONObject, tag: String = echo, ok: Boolean = true) {
            session.receive(JSONObject().put("echo", tag).put("status", if (ok) "ok" else "failed")
                .put("retcode", if (ok) 0 else 1).put("data", data).toString())
        }

        fun identity(id: String = owner) {
            assertEquals("get_login_info", actions.last())
            answer(JSONObject().put("user_id", id))
        }

        fun ready() {
            session.open()
            identity()
            assertTrue(state.ready)
        }

        fun page(vararg ids: Int) {
            assertEquals("get_history_msg", actions.last())
            val messages = JSONArray()
            for (id in ids) messages.put(message(id).apply { remove("post_type"); remove("self_id") })
            answer(JSONObject().put("messages", messages))
        }

        // Match the worker's fail-closed handling of an invalid response or expiration.
        fun failAndClose(block: () -> Unit) {
            val cause = runCatching { block() }.exceptionOrNull()
            assertTrue(cause is IllegalStateException || cause is IllegalArgumentException)
            session.close("停止测试")
            assertFalse(state.ready)
            assertFalse(state.busy)
        }
    }

    private fun message(id: Int, author: String = peer) = JSONObject()
        .put("post_type", if (author == owner) "message_sent" else "message")
        .put("self_id", owner).put("message_type", "private").put("message_id", id)
        .put("user_id", author).put("peer_id", peer).put("time", 1700000000L + id)
        .put("sender", JSONObject().put("user_id", author).put("nickname", "Alice"))
        .put("message", "Mock row")

    @Test fun endpointIsLoopbackOnlyWithoutUserInfoRedirectOrQuery() {
        assertTrue(PersonalBinding.endpoint(endpoint))
        assertTrue(PersonalBinding.endpoint("wss://127.0.0.1:1024/"))
        for (invalid in listOf(
            "ws://127.0.0.1:80", "ws://127.0.0.1:65536", "ws://127.0.0.1:08088",
            "ws://127.0.0.1:8088/?x=1", "ws://127.0.0.1:8088/path#fragment",
            "ws://user@127.0.0.1:8088", "ws://127.0.0.1@example.invalid:8088",
            "ws://127.0.0.1.example.invalid:8088", "ws://localhost:8088", "ws://192.0.2.1:8088",
            "ws://127.0.0.1:8088/%2e%2e/foo", "https://127.0.0.1:8088"
        )) assertFalse(invalid, PersonalBinding.endpoint(invalid))
    }

    @Test fun ignoresPushBeforeIdentityAndOnlyKeepsSelectedConversationAfterward() = with(Fixture()) {
        session.open()
        session.receive(message(1).toString())
        answer(JSONObject().put("user_id", owner), tag = "other-request")
        assertFalse(state.ready)
        assertTrue(written.isEmpty())
        identity()
        session.receive(message(2).toString())
        session.receive(message(3, owner).toString())
        session.receive(message(4, "1111111").toString())
        session.receive(message(5, owner).put("peer_id", "1111111").toString())
        assertEquals(listOf("2" to false, "3" to false), written)
        assertEquals(2, state.added)
        assertEquals(1, state.mine)
    }

    @Test fun historyWaitsForRecheckAndStopsOnRepeatedCursor() = with(Fixture(history = true)) {
        ready()
        assertEquals(listOf("get_login_info", "get_history_msg"), actions)
        page(12, 10)
        assertTrue(written.isEmpty())
        session.receive(message(12).toString())
        identity()
        assertEquals(listOf("12" to false, "10" to true), written)
        assertEquals(1, state.skipped)
        assertTrue(state.older)
        session.more()
        identity()
        assertEquals(10L, frames.last().getJSONObject("params").getLong("message_seq"))
        page(8, 10)
        identity()
        assertEquals(3, state.added)
        assertTrue(state.older)
        session.more()
        identity()
        page(10)
        identity()
        assertFalse(state.older)
        val before = frames.size
        session.more()
        assertEquals(before, frames.size)
        assertEquals(frames.size, frames.map { it.getString("echo") }.distinct().size)
    }

    @Test fun identityChangeDropsPendingHistoryAndAnyLaterEvents() = with(Fixture(history = true)) {
        ready()
        page(10, 11)
        failAndClose { identity("8765432") }
        session.receive(message(15).toString())
        assertTrue(written.isEmpty())
        assertFalse(state.older)
    }

    @Test fun periodicCheckAndCrossAccountPushCannotChangeTheBinding() = with(Fixture()) {
        ready()
        now += 60000L
        session.tick()
        assertEquals(listOf("get_login_info", "get_login_info"), actions)
        identity()
        failAndClose { session.receive(message(9).put("self_id", "1111111").toString()) }
        assertTrue(written.isEmpty())
    }

    @Test fun disabledSendingAndSensitiveTextNeverReachSubmission() {
        for (allow in listOf(false, true)) with(Fixture(send = allow)) {
            ready()
            session.approved(UUID.randomUUID(), if (allow) "验证码 123456" else "Hello")
            assertEquals(listOf("get_login_info"), actions)
            assertTrue(claims.isEmpty())
        }
    }

    @Test fun changedLoginPreventsAnApprovedSendBeforeSubmission() = with(Fixture(send = true)) {
        ready()
        session.approved(UUID.randomUUID(), "Hello")
        assertTrue(claims.isEmpty())
        failAndClose { identity("8765432") }
        assertTrue(claims.isEmpty())
        assertEquals(listOf("get_login_info", "get_login_info"), actions)
        assertTrue(state.delivery.contains("未发送"))
    }

    @Test fun sendRequiresOneClaimAndReceiptIsNotDeliveryOrAnArchiveRow() = with(Fixture(send = true)) {
        ready()
        val id = UUID.randomUUID()
        session.approved(id, "Hello")
        session.approved(id, "Hello")
        assertTrue(claims.isEmpty())
        identity()
        assertEquals(listOf(id to "Hello"), claims)
        assertEquals(listOf("get_login_info", "get_login_info", "send_private_msg"), actions)
        val params = frames.last().getJSONObject("params")
        assertEquals(peer.toLong(), params.getLong("user_id"))
        assertEquals("Hello", params.getJSONArray("message").getJSONObject(0)
            .getJSONObject("data").getString("text"))
        answer(JSONObject().put("message_id", 99), tag = "unrelated")
        assertTrue(state.busy)
        answer(JSONObject().put("message_id", 99))
        assertFalse(state.busy)
        assertTrue(state.delivery.contains("受理"))
        assertFalse(state.delivery.contains("已送达"))
        assertTrue(written.isEmpty())
        session.approved(id, "Changed")
        assertEquals(3, frames.size)
        assertEquals(1, claims.size)
    }

    @Test fun deniedClaimNeverEmitsASendFrame() = with(Fixture(send = true)) {
        ready()
        acceptClaim = false
        session.approved(UUID.randomUUID(), "Hello")
        identity()
        assertEquals(1, claims.size)
        assertEquals(listOf("get_login_info", "get_login_info"), actions)
        assertFalse(state.busy)
    }

    @Test fun timeoutAfterSubmissionDoesNotResendOrAcceptLateSuccess() = with(Fixture(send = true)) {
        ready()
        val id = UUID.randomUUID()
        session.approved(id, "Hello")
        identity()
        now += 18001L
        failAndClose { session.tick() }
        answer(JSONObject().put("message_id", 123))
        session.approved(id, "Hello")
        session.tick()
        assertEquals(1, actions.count { it == "send_private_msg" })
        assertTrue(state.delivery.contains("未知"))
        assertTrue(written.isEmpty())
    }

    @Test fun groupSubmissionRejectsAnAmbiguousOrFailedReceiptWithoutRetry() {
        for (ok in listOf(true, false)) with(Fixture(send = true, group = true)) {
            ready()
            session.approved(UUID.randomUUID(), "Hello")
            identity()
            assertEquals("send_group_msg", actions.last())
            assertEquals(peer.toLong(), frames.last().getJSONObject("params").getLong("group_id"))
            answer(JSONObject(), ok = ok)
            assertTrue(state.delivery.contains(if (ok) "未知" else "拒绝"))
            assertFalse(state.delivery.contains("已送达"))
            assertEquals(1, actions.count { it == "send_group_msg" })
            assertTrue(written.isEmpty())
        }
    }
}
