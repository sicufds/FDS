package app.fds

import app.fds.relay.RelayV3Handler
import app.fds.relay.RelayV3Transport
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayV3TransportTest {
    private val id = "Y7a05fOYydpE-e87yrnLMCxEdaC3Z_Er"
    private val origin = "https://relay.example"
    private val sent = ArrayList<JSONObject>()
    private val closed = ArrayList<Int>()
    private val timers = ArrayList<Pair<Long, Runnable>>()
    private val calls = ArrayList<String>()
    private val handler = object : RelayV3Handler {
        override fun oauth(kind: String, data: JSONObject, resource: String, gen: Int): JSONObject { calls.add("oauth:$kind:$gen"); return JSONObject().put("ok", true) }
        override fun call(tool: String, args: JSONObject, auth: String, resource: String, gen: Int): Pair<Boolean, String> { calls.add("call:$tool:$auth:$gen"); return true to "done" }
    }
    private fun transport() = RelayV3Transport(origin, handler, sign = { _, n -> "sig-" + n.take(4) }, spki = { "SPKI" }, deviceId = { id },
        exec = { it.run() }, later = { ms, r -> timers.add(ms to r) })
    private fun RelayV3Transport.feed(o: JSONObject) = handle({ sent.add(JSONObject(it)) }, { closed.add(it) }, id, o.toString())
    private val nonce = "n".repeat(43)

    @Test fun handshakeThenRepliesCarryGen() {
        val t = transport()
        t.feed(JSONObject().put("type", "challenge").put("device", id).put("origin", origin).put("nonce", nonce))
        assertEquals("hello", sent.last().getString("type")); assertEquals("sig-nnnn", sent.last().getString("sig"))
        // 连上之前的请求不处理
        t.feed(JSONObject().put("type", "oauth").put("requestId", "r0").put("gen", 0).put("kind", "verify"))
        assertTrue(calls.isEmpty())
        t.feed(JSONObject().put("type", "welcome").put("gen", 5))
        assertTrue(t.connected)
        t.feed(JSONObject().put("type", "oauth").put("requestId", "r1").put("gen", 5).put("kind", "submit"))
        assertEquals("reply", sent.last().getString("type")); assertEquals("r1", sent.last().getString("requestId")); assertEquals(5, sent.last().getInt("gen"))
        // 旧代次丢弃
        t.feed(JSONObject().put("type", "call").put("id", "c1").put("gen", 4).put("tool", "screen_read").put("auth", "A"))
        assertEquals(listOf("oauth:submit:5"), calls)
        t.feed(JSONObject().put("type", "call").put("id", "c2").put("gen", 5).put("tool", "screen_read").put("auth", "A"))
        assertEquals("call:screen_read:A:5", calls.last()); assertEquals(5, sent.last().getInt("gen"))
    }

    @Test fun refusesForeignChallenges() {
        val t = transport()
        t.feed(JSONObject().put("type", "challenge").put("device", id).put("origin", "https://evil.example").put("nonce", nonce))
        t.feed(JSONObject().put("type", "challenge").put("device", "x".repeat(32)).put("origin", origin).put("nonce", nonce))
        assertEquals(listOf(4002, 4002), closed)
        assertTrue(sent.isEmpty())
    }

    @Test fun disconnectDropsGenAndBacksOff() {
        val t = transport()
        t.feed(JSONObject().put("type", "welcome").put("gen", 2))
        t.lost("x")
        assertFalse(t.connected)
        t.feed(JSONObject().put("type", "call").put("id", "c").put("gen", 2).put("tool", "t").put("auth", "A"))
        assertTrue(calls.isEmpty())
        t.lost("y")
        assertEquals(listOf(2000L, 4000L), timers.map { it.first })
        t.stop(); t.lost("z")
        assertEquals(2, timers.size)
    }
}
