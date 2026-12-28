package app.fds.mcp

import app.fds.core.cage.CageClock
import app.fds.core.cage.Ban
import app.fds.core.cage.Cage
import app.fds.core.cage.CageGate
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.cage.CageRecord
import app.fds.core.cage.Targets
import app.fds.core.cage.Kind
import app.fds.core.cage.ToolEffects
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.*
import org.junit.Test

class McpTest {
    private fun o(j: String) = Json.parseToJsonElement(j) as JsonObject
    /** 照着顺序回答；{ID} 换成那一问的编号。 */
    private class Fake(vararg val replies: Triple<Int, String, String>) : McpClient.Post { val sent = ArrayList<JsonObject>(); val heads = ArrayList<Pair<String?, String?>>(); var at = 0
        override fun send(json: String, session: String?, version: String?): McpClient.Reply { val q = Json.parseToJsonElement(json) as JsonObject; sent.add(q); heads.add(session to version)
            if ("id" !in q) return McpClient.Reply(202, "", null, ByteArray(0).inputStream()) {}
            val (code, type, body) = replies[at++]; return McpClient.Reply(code, type, if (at == 1) "S1" else null, body.replace("{ID}", q["id"].toString()).toByteArray().inputStream()) {} } }
    private val hello = Triple(200, "application/json", """{"jsonrpc":"2.0","id":{ID},"result":{"protocolVersion":"2025-06-18","capabilities":{},"serverInfo":{"name":"天气","version":"1"}}}""")

    @Test fun shakesHandsListsAndCalls() {
        val f = Fake(hello, Triple(200, "application/json", """{"jsonrpc":"2.0","id":{ID},"result":{"tools":[{"name":"now","description":"看天气","inputSchema":{"type":"object"}}],"nextCursor":"p2"}}"""),
            Triple(200, "text/event-stream; charset=utf-8", "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\"}\n\n: 心跳\ndata: {\"jsonrpc\":\"2.0\",\"id\":{ID},\r\ndata: \"result\":{\"tools\":[{\"name\":\"b\"}]}}\r\n\r\n"),
            Triple(200, "text/event-stream", "data: {\"jsonrpc\":\"2.0\",\"id\":\"{ID}\",\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"晴\"}]}}"))
        val m = McpClient(f); m.open(); assertEquals("天气", m.title); assertEquals(listOf("now", "b"), m.tools().map { it.name }); assertEquals("晴", McpRules.split(m.call("now", o("""{"city":"北京"}"""))).first)
        assertEquals(listOf("initialize", "notifications/initialized", "tools/list", "tools/list", "tools/call"), f.sent.map { (it["method"] as JsonPrimitive).content })
        assertEquals(null to null, f.heads[0]); assertTrue(f.heads.drop(1).all { it == "S1" to "2025-06-18" }); assertEquals("p2", ((f.sent[3]["params"] as JsonObject)["cursor"] as JsonPrimitive).content)
    }

    @Test fun troubleIsExplained() {
        fun fail(vararg r: Triple<Int, String, String>) = assertThrows(McpClient.Failed::class.java) { McpClient(Fake(*r)).also { it.open() }.call("x", o("{}")) }
        assertTrue("令牌" in fail(Triple(401, "", "")).message!!); assertTrue("/mcp" in fail(Triple(404, "text/html", "")).message!!); assertTrue("不是 JSON" in fail(Triple(200, "text/html", "<html>")).message!!); assertTrue("没有跟过去" in fail(Triple(302, "", "")).message!!)
        assertTrue("版本" in fail(Triple(200, "application/json", """{"id":{ID},"result":{"protocolVersion":"1999-01-01"}}""")).message!!)
        assertTrue(fail(hello, Triple(404, "", "")).lost); assertFalse("别的错不能自动重来", fail(hello, Triple(500, "", "")).lost)
        assertTrue("坏了" in fail(hello, Triple(200, "application/json", """{"id":{ID},"error":{"code":-1,"message":"坏了"}}""")).message!!); assertTrue("没有给出答复" in fail(hello, Triple(200, "text/event-stream", "data: {}\n\n")).message!!)
    }

    @Test fun moneyAndPasswordsAreOff() {
        val none = o("{}")
        for (t in listOf("create_payment", "payInvoice", "checkout", "transfer-funds", "buy_ticket", "帮我付款")) assertNotNull(t, McpRules.no(t, none))
        for (t in listOf("get_payment_status", "search", "create_issue", "list-transfers", "display", "repay_reminder_text")) assertNull(t, McpRules.no(t, none))
        for (a in listOf("""{"password":"x"}""", """{"user":{"userPassword":"x"}}""", """{"l":[{"cvv":1}]}""", """{"验证码":"1"}""")) assertNotNull(a, McpRules.no("login", o(a)))
        assertNull(McpRules.no("search", o("""{"spin":1,"pinned":true,"text":"password"}""")))
    }

    @Test fun addressesAndTokens() {
        assertNull(McpBook.wrong("https://a.example.com/mcp?key=1")); for (x in listOf("http://a.example.com/mcp", "a.example.com", "https://me:pw@a.example.com/", "https://localhost/mcp")) assertNotNull(x, McpBook.wrong(x))
        assertNull(McpBook.header(" ")); assertEquals("Authorization" to "Bearer abc", McpBook.header("abc")); assertEquals("Authorization" to "Bearer abc", McpBook.header("Bearer abc")); assertEquals("X-Api-Key" to "abc", McpBook.header("X-Api-Key: abc"))
    }

    @Test fun picturesComeBackAsFiles() {
        val (t, f) = McpRules.split(o("""{"content":[{"type":"text","text":"一"},{"type":"image","mimeType":"image/png","data":"AQID"},{"type":"resource","resource":{"uri":"x","text":"二"}},{"type":"image","data":"%%%="}]}"""))
        assertTrue(t.startsWith("一\n二")); assertArrayEquals(byteArrayOf(1, 2, 3), f.first().data); assertEquals("png", McpRules.suffix(f.first().type)); assertEquals("""{"a":1}""", McpRules.split(o("""{"structuredContent":{"a":1}}""")).first)
    }

    // ---- 权限 ----

    private fun gate(local: Boolean, level: Level, site: String?, bans: Set<Ban> = emptySet()): CageGate.Verdict {
        val r = CageRecord(level, fallback = Level.CHAT, bans = bans); val e = ToolEffects.of("mcp.call") { "" }!!; val now = CageClock(1, 1000)
        val t = if (site == null) Targets(emptyMap(), setOf(Kind.SITE)) else Targets(mapOf(Kind.SITE to setOf(site)), emptySet())
        return CageGate.decide(CageGate.Query("mcp.call", e, t, local, r, Cage.snapshot(if (local) "local:a" else "ext:a", true, r, Level.Z, now, false, true, true, false, false), now)).verdict
    }
    @Test fun itFollowsTheAgentsLevelAndBans() {
        assertEquals(CageGate.Verdict.ASK, gate(true, Level.Z, "a.com")); assertEquals(CageGate.Verdict.ASK, gate(true, Level.G, "a.com")); assertEquals(CageGate.Verdict.DIRECT, gate(true, Level.T, "a.com")); assertEquals(CageGate.Verdict.DENY, gate(true, Level.CHAT, "a.com"))
        for (l in listOf(Level.Z, Level.G, Level.T)) assertEquals("外面的 AI 不能用用户的令牌", CageGate.Verdict.DENY, gate(false, l, "a.com"))
        val ban = setOf(Ban(Ban.ALL, Kind.SITE, "a.com")); assertEquals(CageGate.Verdict.DENY, gate(true, Level.T, "x.a.com", ban)); assertEquals("认不出是哪个网站，按禁止算", CageGate.Verdict.DENY, gate(true, Level.T, null, ban)); assertEquals(CageGate.Verdict.DIRECT, gate(true, Level.T, "b.com", ban))
        assertNotNull(app.fds.plugin.PluginManifest("x", "x", "", 1, app.fds.plugin.PluginPermission.values().toSet(), emptySet()).refuse("mcp.call", buildJsonObject { }))
    }
}
