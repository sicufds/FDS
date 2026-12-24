package app.fds.relay.pair

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 线上契约：用 Relay 服务端（tests/relay-v3-draft/v3.mjs）真实发出的字段形状驱动 PairingBridge，
 * 并按服务端的校验正则检查手机回复。任何一端改字段名都会在这里先红。
 */
class PairingWireContractTest {
    @get:Rule val tmp = TemporaryFolder()
    private val origin = "https://relay.example"
    private val resource = origin + "/mcp-v3/" + "a".repeat(32)
    private val redirect = "https://client.example/oauth/return"
    private var now = 100000L
    private val core by lazy { PairingCore(resource, PairingStore(tmp.newFolder("p")) {}, { now }, { now }) }
    private val bridge by lazy { PairingBridge(core) }

    // 服务端校验（来自 v3.mjs / index.js）
    private val pendingRe = Regex("^[A-Za-z0-9_-]{16,64}$")
    private val codeRe = Regex("^[A-Z0-9]{8}$")

    private fun register(ch: app.fds.relay.RelayV3Handler, gen: Int) = ch.oauth("register",
        JSONObject().put("client_name", "ChatGPT").put("redirect_uris", JSONArray().put(redirect)), resource, gen)

    private fun txn(client: String) = JSONObject()
        .put("response_type", "code").put("client_id", client).put("redirect_uri", redirect)
        .put("code_challenge", PairingCore.sha("v".repeat(60))).put("code_challenge_method", "S256")
        .put("state", "st").put("resource", resource).put("scope", "fds:invoke")

    @Test fun serverShapedMessagesRoundTrip() {
        val ch = bridge.bind(3) {}
        val r = register(ch, 3)
        assertTrue(r.toString(), r.optBoolean("ok"))
        val client = r.getString("client_id")
        assertTrue(client.length in 1..200) // readTxn: client_id 1..200

        val (code, until) = bridge.newCode()!!
        assertTrue(codeRe.matches(code)); assertTrue(until > now)
        val s = ch.oauth("submit", JSONObject().put("code", code).put("txn", txn(client)), resource, 3)
        assertTrue(s.toString(), s.optBoolean("ok"))
        assertTrue(pendingRe.matches(s.getString("pending")))
        assertEquals(1, bridge.pending().size)

        // 未经本人确认：随便一个授权码换不到令牌，错误码是标准 OAuth 错误
        val t = ch.oauth("token", JSONObject().put("grant_type", "authorization_code").put("code", "c".repeat(43))
            .put("client_id", client).put("redirect_uri", redirect).put("code_verifier", "v".repeat(60)).put("resource", resource), resource, 3)
        assertFalse(t.optBoolean("ok")); assertEquals("invalid_grant", t.getString("error"))
        val u = ch.oauth("token", JSONObject().put("grant_type", "password").put("client_id", client).put("resource", resource), resource, 3)
        assertEquals("unsupported_grant_type", u.getString("error"))
        val v = ch.oauth("verify", JSONObject().put("token", "t".repeat(43)).put("resource", resource), resource, 3)
        assertFalse(v.optBoolean("ok")); assertEquals(401, v.getInt("status"))
        // 工具调用一律拒绝
        assertFalse(ch.call("screen.read", JSONObject(), "t".repeat(43), resource, 3).first)
    }

    @Test fun wrongGenOrResourceOrStaleChannelRejected() {
        val ch = bridge.bind(3) {}
        assertEquals("invalid_target", register(ch, 2).getString("error"))
        assertEquals("invalid_target", ch.oauth("register", JSONObject(), resource + "x", 3).getString("error"))
        val ch2 = bridge.bind(4) {}
        assertEquals("invalid_target", register(ch, 3).getString("error")) // 旧连接作废
        assertTrue(register(ch2, 4).optBoolean("ok"))
        ch2.disconnected()
        assertEquals("invalid_target", register(ch2, 4).getString("error"))
        // 未绑定时一律未就绪
        assertFalse(bridge.oauth("register", JSONObject(), resource, 4).optBoolean("ok"))
    }

    @Test fun malformedPayloadsAreInvalidRequest() {
        val ch = bridge.bind(1) {}
        assertEquals("invalid_request", ch.oauth("register", JSONObject().put("client_name", "x"), resource, 1).getString("error"))
        assertEquals("invalid_request", ch.oauth("submit", JSONObject().put("code", "ABCD2345"), resource, 1).getString("error"))
        assertEquals("invalid_request", ch.oauth("nope", JSONObject(), resource, 1).getString("error"))
        val client = register(ch, 1).getString("client_id")
        val bad = txn(client).put("code_challenge_method", "plain")
        assertFalse(ch.oauth("submit", JSONObject().put("code", bridge.newCode()!!.first).put("txn", bad), resource, 1).optBoolean("ok"))
        assertTrue(bridge.pending().isEmpty())
    }

    private val events = mutableListOf<JSONObject>()
    private val channel by lazy { bridge.bind(7) { events.add(JSONObject(it)) } }
    private val clientId by lazy { register(channel, 7).getString("client_id") }
    private val state = "a+b &=?%#中文"

    private fun submit(): String {
        val tx = txn(clientId).put("state", state)
        val data = JSONObject().put("code", bridge.newCode()!!.first).put("txn", tx)
        return channel.oauth("submit", data, resource, 7).getString("pending")
    }

    private fun approvedCode(): String {
        val id = submit()
        val (body, action) = checkNotNull(bridge.captureConfirmationForTest(id))
        assertTrue(body.contains("client.example"))
        assertTrue(body.contains("ChatGPT"))
        assertTrue(events.isEmpty())
        assertTrue(bridge.connections().isEmpty())
        action()
        assertNull(bridge.captureConfirmationForTest(id))
        assertThrows(IllegalStateException::class.java) { action() }
        val event = events.single()
        assertEquals("oauth_event", event.getString("type"))
        assertEquals("approved", event.getString("op"))
        assertEquals(id, event.getString("pending"))
        assertEquals(7, event.getInt("gen"))
        val uri = java.net.URI(event.getString("location"))
        assertEquals(redirect, uri.toString().substringBefore('?'))
        val fields = uri.rawQuery.split('&')
        assertEquals(2, fields.size)
        val query = fields.associate {
            it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }
        assertEquals(state, query["state"])
        assertTrue(bridge.connections().isEmpty())
        return query.getValue("code").also { assertTrue(it.matches(Regex("[A-Za-z0-9_-]{43}"))) }
    }

    private fun exchange(code: String): JSONObject = channel.oauth("token", JSONObject()
        .put("grant_type", "authorization_code").put("code", code).put("client_id", clientId)
        .put("redirect_uri", redirect).put("code_verifier", "v".repeat(60))
        .put("resource", resource), resource, 7)

    private fun refresh(token: String): JSONObject = channel.oauth("token", JSONObject()
        .put("grant_type", "refresh_token").put("client_id", clientId)
        .put("refresh_token", token).put("resource", resource), resource, 7)

    private fun verify(token: String): JSONObject = channel.oauth("verify", JSONObject()
        .put("token", token).put("resource", resource), resource, 7)

    @Test fun confirmedWireExchangeDefaultDenialRotationAndRevocation() {
        val code = approvedCode()
        val first = exchange(code).getJSONObject("token")
        assertEquals("invalid_grant", exchange(code).getString("error"))
        assertEquals("Bearer", first.getString("token_type"))
        assertEquals("fds:invoke", first.getString("scope"))
        assertEquals(900, first.getInt("expires_in"))
        val access = first.getString("access_token")
        assertTrue(verify(access).getBoolean("ok"))
        val args = JSONObject().put("tool", "calc.eval").put("args", JSONObject().put("expr", "2+3"))
        val replies = mutableListOf<Boolean>()
        channel.dispatch("c1", "fds_call", args, access, resource, 7) { r -> replies.add(r.ok) }
        assertEquals(listOf(false), replies)
        val second = refresh(first.getString("refresh_token")).getJSONObject("token")
        val next = second.getString("access_token")
        assertEquals(401, verify(access).getInt("status"))
        assertTrue(verify(next).getBoolean("ok"))
        bridge.revoke(bridge.connections().single().id)
        assertTrue(bridge.connections().isEmpty())
        assertEquals(401, verify(next).getInt("status"))
        assertEquals("invalid_grant", refresh(second.getString("refresh_token")).getString("error"))
    }

    @Test fun lateConfirmationAfterExpiryCannotEmitCode() {
        val id = submit()
        val action = bridge.captureConfirmationForTest(id)!!.second
        now += 120_000
        assertThrows(IllegalStateException::class.java) { action() }
        assertTrue(events.isEmpty())
        assertTrue(bridge.connections().isEmpty())
    }

    @Test fun lateConfirmationCannotFollowReconnectedChannelWithSameGeneration() {
        val action = bridge.captureConfirmationForTest(submit())!!.second
        channel.disconnected()
        bridge.bind(7) { events.add(JSONObject(it)) }
        assertThrows(IllegalStateException::class.java) { action() }
        assertTrue(events.isEmpty())
    }

    @Test fun denialWinsAgainstOutstandingConfirmation() {
        val id = submit()
        val action = bridge.captureConfirmationForTest(id)!!.second
        bridge.deny(id)
        assertThrows(IllegalStateException::class.java) { action() }
        assertEquals("denied", events.single().getString("op"))
        assertFalse(events.single().getString("location").contains("code="))
        assertTrue(bridge.connections().isEmpty())
    }

    @Test fun tokenErrorsDistinguishUnknownGrantFromIncompleteSupportedGrant() {
        fun error(data: JSONObject) = channel.oauth("token", data, resource, 7).getString("error")
        assertEquals("unsupported_grant_type", error(JSONObject().put("grant_type", "password")))
        assertEquals("invalid_request", error(JSONObject()))
        assertEquals("invalid_request", error(JSONObject().put("grant_type", "")))
        assertEquals("invalid_request", error(JSONObject().put("grant_type", "refresh_token")))
    }
}
