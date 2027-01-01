package app.fds.relay.pair

import app.fds.RemoteCaller
import app.fds.Workspaces
import app.fds.core.execution.RequestCoordinator
import app.fds.core.execution.InMemoryAuditSink
import app.fds.core.policy.PolicyEngine
import app.fds.core.policy.StaticCapabilityChecker
import app.fds.core.tool.*
import kotlinx.serialization.json.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask

class PairingV3Test {
    @get:Rule val tmp = TemporaryFolder()
    private val dir by lazy { tmp.newFolder("phone") }
    private val resource = "https://relay.example/mcp-v3/" + "a".repeat(32)
    private val redirect = "https://client.example/oauth/return"
    private val verifier = "x".repeat(60)
    private var now = 100000L
    private var sync = 0
    private var fail = -1
    private fun load() = PairingCore(resource, PairingStore(dir) {
        if (++sync == fail) error("sync failed")
    }, { now }, { now })
    private val core by lazy { load() }
    private val s by lazy { core.open(1) }
    private val id by lazy { core.register(s, "demo", listOf(redirect))!! }
    private fun tx(uri: String = redirect, scope: String = PairingCore.SCOPE, aud: String = resource) =
        PairingCore.Txn(id, uri, PairingCore.sha(verifier), aud, "abc", scope)
    private fun submit() = core.submit(s, core.newCode(s), tx())!!
    private fun grant() = core.decide(s, submit(), true)!!.code!!
    private fun exchange(code: String, proof: String = verifier) =
        core.exchange(s, code, id, redirect, proof, resource)
    private fun login() = exchange(grant())!!

    @Test fun exactBindingsAndFiveAttempts() {
        assertNull(core.register(s, "bad", listOf("https://a@b.example/x")))
        val code = core.newCode(s)
        assertNull(core.submit(s, code, tx(redirect + "/")))
        assertNull(core.submit(s, code, tx(scope = "admin")))
        assertNull(core.submit(s, code, tx(aud = resource + "x")))
        repeat(5) { assertNull(core.submit(s, "00000000", tx())) }
        assertNull(core.submit(s, code, tx()))
        val next = core.newCode(s)
        now += 120000
        assertNull(core.submit(s, next, tx()))
    }

    @Test fun approvalIsSingleUseEvenAtExpiryAndAfterCancel() {
        val p = submit()
        now += 120000
        assertNull(core.decide(s, p, true))
        val q = submit()
        assertNull(core.decide(s, q, false)!!.code)
        assertNull(core.decide(s, q, true))
        val r = submit()
        core.cancelCode()
        assertNull(core.decide(s, r, true))
        val u = submit()
        assertNotNull(core.decide(s, u, true))
        assertNull(core.decide(s, u, true))
    }

    @Test fun staleSessionWithSameGenerationCannotApprove() {
        val p = submit()
        val s2 = core.open(1)
        core.close(s)
        assertNull(core.decide(s, p, true))
        assertNull(core.decide(s2, p, true))
        assertNull(core.submit(s, core.newCode(s2), tx()))
    }

    @Test fun wrongVerifierOrExpiredGrantDoesNotCreateConnection() {
        val code = grant()
        assertNull(exchange(code, "z".repeat(60)))
        assertNull(exchange(code))
        val next = grant()
        now += 60000
        assertNull(exchange(next))
        assertTrue(core.connections().isEmpty())
    }

    @Test fun simultaneousExchangeHasOneWinner() {
        val code = grant()
        val gate = CountDownLatch(1)
        val jobs = List(8) { FutureTask { gate.await(); exchange(code) }.also { Thread(it).start() } }
        gate.countDown()
        assertEquals(1, jobs.count { it.get() != null })
    }

    @Test fun accessExpiresAndNeverSurvivesRestart() {
        val t = login()
        assertNotNull(core.verify(s, t.access, resource))
        assertNull(core.verify(s, t.access, resource + "x"))
        assertNull(core.refresh(s, t.refresh, id, resource + "x"))
        assertNull(core.refresh(s, t.refresh, "other", resource))
        now += 900000
        assertNull(core.verify(s, t.access, resource))
        val next = core.refresh(s, t.refresh, id, resource)!!
        val disk = dir.listFiles()!!.single().readText()
        assertFalse(disk.contains(next.access) || disk.contains(next.refresh))
        val restored = load()
        val ws = restored.open(2)
        assertNull(restored.verify(ws, next.access, resource))
        assertNotNull(restored.refresh(ws, next.refresh, id, resource))
    }

    @Test fun parallelRefreshSharesOneRotationInsteadOfRevoking() {
        val t = login()
        val gate = CountDownLatch(1)
        val jobs = List(6) { FutureTask { gate.await(); core.refresh(s, t.refresh, id, resource) }.also { Thread(it).start() } }
        gate.countDown()
        val got = jobs.map { it.get()!! }
        assertEquals(1, got.map { it.refresh }.toSet().size)
        assertNotNull(core.verify(s, got[0].access, resource))
        assertNull(core.verify(s, t.access, resource))
    }

    @Test fun reconnectWorksAfterRegistrationExpiresOrAppRestarts() {
        assertNotNull(submit())
        now += 3_600_000
        assertNotNull(core.submit(s, core.newCode(s), tx()))
        val again = load()
        val ws = again.open(5)
        val p = again.submit(ws, again.newCode(ws), tx())!!
        assertEquals("client.example", again.pending()!!.name)
        val code = again.decide(ws, p, true)!!.code!!
        assertNotNull(again.exchange(ws, code, id, redirect, verifier, resource))
        // 配对码、地址格式照样要对
        assertNull(again.submit(ws, "00000000", tx()))
        assertNull(again.submit(ws, again.newCode(ws), tx("http://client.example/x")))
        assertNull(again.submit(ws, again.newCode(ws), tx("https://a@client.example/x")))
    }

    /** 换好了，回复却没送到（FDS 正好被系统关掉）：对方只有旧的一把，不能因此把配对撤销。 */
    @Test fun aLostReplyDoesNotCostThePairing() {
        val t = login(); assertNotNull(core.verify(s, t.access, resource))
        val lost = core.refresh(s, t.refresh, id, resource)!!
        now += 3_600_000; val again = load(); val w = again.open(2)            // FDS 重新启动，内存里的都没了
        val got = again.refresh(w, t.refresh, id, resource); assertNotNull(got)
        now += 3_600_000; val third = load(); val x = third.open(3)            // 再丢一次也一样
        val ok = third.refresh(x, t.refresh, id, resource)!!; assertNotNull(third.verify(x, ok.access, resource))
        assertEquals(1, third.connections().size)
        // 用上新的以后，旧的再出现仍然整个撤销，而且重启后也记得
        now += 3_600_000; val last = load(); val y = last.open(4)
        assertNull(last.refresh(y, t.refresh, id, resource)); assertTrue(last.connections().isEmpty())
        assertNull(last.refresh(y, lost.refresh, id, resource)); assertNull(last.refresh(y, ok.refresh, id, resource))
    }
    /** 丢掉的那一份不是真丢了，而是在别人手里：他一用就整个撤销。 */
    @Test fun theLostOneIsNeverHonoured() {
        val t = login(); val lost = core.refresh(s, t.refresh, id, resource)!!
        now += 3_600_000; val again = load(); val w = again.open(2)
        assertNotNull(again.refresh(w, t.refresh, id, resource))
        assertNull(again.refresh(w, lost.refresh, id, resource)); assertTrue(again.connections().isEmpty())
        val u = PairingStore(dir) { }; assertTrue(u.load().isEmpty())
    }

    @Test fun oldRefreshOutsideGraceOrFromOtherClientStillRevokes() {
        val t = login()
        val a = core.refresh(s, t.refresh, id, resource)!!
        assertNotNull(core.verify(s, a.access, resource))   // 对方已经用上新的一份
        now += 60000
        assertNull(core.refresh(s, t.refresh, id, resource))
        assertNull(core.verify(s, a.access, resource))
        val u = login()
        val b = core.refresh(s, u.refresh, id, resource)!!
        assertNull(core.refresh(s, u.refresh, "other", resource))
        assertNull(core.verify(s, b.access, resource))
    }

    @Test fun replayAfterTwentyRotationsRevokesFamilyOnDisk() {
        val first = login()
        var t = first
        repeat(24) { t = core.refresh(s, t.refresh, id, resource)!! }
        assertNull(core.refresh(s, first.refresh, id, resource))
        assertNull(core.verify(s, t.access, resource))
        val restored = load()
        assertNull(restored.refresh(restored.open(1), t.refresh, id, resource))
    }

    @Test fun revokeAllInvalidatesInFlightAndPersisted() {
        val t = login()
        val code = grant()
        val p = submit()
        core.revokeAll()
        assertNull(core.decide(s, p, true))
        assertNull(exchange(code))
        assertNull(core.verify(s, t.access, resource))
        assertTrue(load().connections().isEmpty())
    }

    @Test fun syncFailureLocksStoreAcrossRestart() {
        val t = login()
        fail = sync + 1
        assertThrows(IllegalStateException::class.java) { core.revokeAll() }
        assertThrows(IllegalStateException::class.java) { core.verify(s, t.access, resource) }
        assertThrows(IllegalStateException::class.java) { load() }
    }

    /** 系统时间被校时往回拨：连接照常，期限不变长；开机计时倒退才是真的不对。 */
    @Test fun clockRollbackKeepsTheServiceAndNeverExtendsIt() {
        var wall = 1_000_000_000_000L; var up = 50_000L; val kept = mutableListOf<PairingCore.Connection>()
        val store = object : PairingCore.Store {
            override fun load() = kept.toList()
            override fun save(rows: List<PairingCore.Connection>) { kept.clear(); kept.addAll(rows) }
        }
        fun make() = PairingCore(resource, store, { wall }, { up })
        var c = make(); var g = c.open(1)
        val id = c.register(g, "a", listOf(redirect))!!; val p = c.submit(g, c.newCode(g), PairingCore.Txn(id, redirect, PairingCore.sha(verifier), resource, "s", PairingCore.SCOPE))!!
        var t = c.exchange(g, c.decide(g, p, true)!!.code!!, id, redirect, verifier, resource)!!
        wall -= 3_600_000; up += 1_000; assertNotNull(c.verify(g, t.access, resource)); t = c.refresh(g, t.refresh, id, resource)!!; assertEquals(1, c.connections().size)
        // 重启后系统时间仍然落后，也能启动
        c = make(); g = c.open(2); assertEquals(1, c.connections().size)
        // 时间一直停在过去，7 天没用照样到期
        up += 7L * 86_400_000 + 1_000; assertEquals(0, c.connections().size); assertNull(c.refresh(g, t.refresh, id, resource))
        up -= 10; assertThrows(IllegalStateException::class.java) { c.connections() }
    }

    @Test fun wireRegistrationSubmissionAndDenialPreserveState() {
        val ui = PairingBridge(core)
        val sent = mutableListOf<String>()
        val link = ui.bind(7) { sent.add(it) }
        val reg = org.json.JSONObject().put("client_name", "client")
            .put("redirect_uris", org.json.JSONArray().put(redirect))
        val client = link.oauth("register", reg, resource, 7).getString("client_id")
        val code = ui.newCode()!!.first
        val tx = org.json.JSONObject().put("client_id", client).put("redirect_uri", redirect)
            .put("response_type", "code").put("code_challenge", PairingCore.sha(verifier))
            .put("code_challenge_method", "S256").put("resource", resource)
            .put("scope", "fds:invoke").put("state", "a&b")
        val data = org.json.JSONObject().put("txn", tx).put("code", code)
        assertFalse(link.oauth("submit", data, resource, 8).getBoolean("ok"))
        assertTrue(ui.codeActive(code))
        val p = link.oauth("submit", data, resource, 7).getString("pending")
        assertFalse(ui.codeActive(code))
        assertEquals(p, ui.pending().single().id)
        ui.deny(p)
        ui.deny(p)
        val event = org.json.JSONObject(sent.single())
        assertEquals(7, event.getInt("gen"))
        assertEquals("denied", event.getString("op"))
        assertEquals(redirect + "?error=access_denied&state=a%26b", event.getString("location"))
        link.disconnected()
        assertNull(ui.newCode())
    }

    @Test fun wireTokenVerificationDoesNotAuthorizeTools() {
        val t = login()
        val ui = PairingBridge(core)
        val link = ui.bind(3) {}
        val data = org.json.JSONObject().put("token", t.access).put("resource", resource)
        assertTrue(link.oauth("verify", data, resource, 3).getBoolean("ok"))
        assertFalse(link.call("fs.write", org.json.JSONObject(), t.access, resource, 3).first)
        val replacement = ui.bind(3) {}
        link.disconnected()
        assertFalse(link.oauth("verify", data, resource, 3).getBoolean("ok"))
        assertTrue(replacement.oauth("verify", data, resource, 3).getBoolean("ok"))
        ui.revokeAll()
        assertFalse(replacement.oauth("verify", data, resource, 3).getBoolean("ok"))
    }

    @Test fun interruptedRotationAfterRenameFailsClosed() {
        val t = login()
        fail = sync + 2
        assertThrows(IllegalStateException::class.java) { core.refresh(s, t.refresh, id, resource) }
        assertThrows(IllegalStateException::class.java) { load() }
    }

    @Test fun disconnectDiscardsQueuedRegistrationWithReusedGeneration() {
        val ui = PairingBridge(core)
        val jobs = mutableListOf<Runnable>()
        val sent = mutableListOf<String>()
        val device = "a".repeat(32)
        val origin = "https://relay.example"
        val transport = app.fds.relay.RelayV3Transport(origin, ui, sign = { _, _ -> "sig" },
            spki = { "test" }, deviceId = { device }, exec = { jobs.add(it) }, later = { _, _ -> })
        fun feed(m: org.json.JSONObject) = transport.handle({ sent.add(it) }, { error("close") }, device, m.toString())
        fun welcome() {
            feed(org.json.JSONObject().put("type", "challenge").put("device", device)
                .put("origin", origin).put("nonce", "n".repeat(43)))
            feed(org.json.JSONObject().put("type", "welcome").put("gen", 1))
        }
        welcome()
        val code = ui.newCode()!!.first
        val req = org.json.JSONObject().put("type", "oauth").put("kind", "register").put("gen", 1)
            .put("resource", resource).put("requestId", "id").put("data", org.json.JSONObject()
                .put("client_name", "client").put("redirect_uris", org.json.JSONArray().put(redirect)))
        feed(req)
        transport.lost("offline")
        assertNull(ui.newCode())
        welcome()
        jobs.single().run()
        assertEquals(2, sent.size)
        feed(req)
        jobs.last().run()
        assertTrue(org.json.JSONObject(sent.last()).getBoolean("ok"))
        transport.stop()
        assertNull(ui.newCode())
        assertFalse(ui.codeActive(code))
    }

    private val observed = java.util.concurrent.CopyOnWriteArrayList<RequestCoordinator.RequestContext>()
    private fun coordinator(action: () -> Unit = {}, before: () -> Unit = {}): RequestCoordinator {
        val calc = object : Tool {
            override val descriptor = ToolDescriptor("calc.eval", 1, "calc", "test",
                Json.parseToJsonElement("""{"type":"object","properties":{"expr":{"type":"string"}},"required":["expr"],"additionalProperties":false}""").jsonObject,
                RiskLevel.LOW, setOf(Capability.LAUNCH_APPS), ApprovalMode.NEVER, 15000, true)
            override fun describeAction(arguments: JsonObject) = "calc"
            override fun execute(arguments: JsonObject): JsonObject {
                check(RemoteCaller.active && Workspaces.currentId() == Workspaces.REMOTE)
                val ctx = checkNotNull(RequestCoordinator.externalContext())
                check(ctx.argumentHash == VerifiedTools.digest(arguments))
                check(arguments["expr"]?.jsonPrimitive?.content == "2+3")
                observed.add(ctx)
                action()
                val n = app.fds.core.isolation.ArithmeticKernel.evaluate(arguments.getValue("expr").jsonPrimitive.content)
                return buildJsonObject { put("result", n.toLong().toString()); put("private", "never transmit") }
            }
        }
        return RequestCoordinator(ToolRegistry().apply { register(calc) },
            PolicyEngine(StaticCapabilityChecker(setOf(Capability.LAUNCH_APPS))), InMemoryAuditSink(),
            guard = { _, _ -> before(); null })
    }
    private fun wire() = JSONObject().put("tool", "calc.eval").put("args", JSONObject().put("expr", "2+3"))
    private fun invoke(link: app.fds.relay.RelayV3Handler, token: String, rid: String = "c1",
                       payload: JSONObject = wire()): Pair<Boolean, String> {
        val replies = mutableListOf<Pair<Boolean, String>>()
        link.dispatch(rid, "fds_call", payload, token, resource, 6) { r -> replies.add(r.ok to r.text) }
        return replies.single()
    }

    @Test fun contextBoundThroughWorkerAndReplayDenied() {
        val t = login()
        val payload = wire()
        val c = coordinator()
        val link = PairingBridge(core, VerifiedTools(c, {
            check(it.contains("2+3"))
            payload.getJSONObject("args").put("expr", "other")
            true
        }, { now })).bind(6) {}
        assertEquals(true to "5", invoke(link, t.access, payload = payload))
        assertFalse(invoke(link, t.access).first)
        val ctx = observed.single()
        assertEquals(id, ctx.clientId)
        assertEquals(core.connections().single().id, ctx.connectionId)
        assertEquals("c1", ctx.requestId)
        assertEquals(6L, ctx.generation)
        assertEquals(resource, ctx.resource)
        assertNull(RequestCoordinator.externalContext())
        assertFalse(RemoteCaller.active)
        assertTrue(c.approve("relay-v3:" + ctx.taskId) is ToolResult.Failure)
    }

    @Test fun unknownToolBadAuthExtraFieldAndDenialNeverRun() {
        val t = login()
        var prompts = 0
        val link = PairingBridge(core, VerifiedTools(coordinator(), { prompts++; false }, { now })).bind(6) {}
        assertFalse(invoke(link, "invalid").first)
        assertFalse(invoke(link, t.access, "bad", wire().put("tool","fs.write")).first)
        assertFalse(invoke(link, t.access, "flag", wire().put("approved",true)).first)
        assertFalse(invoke(link, t.access, "extra", wire().apply { getJSONObject("args").put("path","x") }).first)
        assertFalse(invoke(link, t.access).first)
        assertEquals(1, prompts)
        assertTrue(observed.isEmpty())
    }

    @Test fun revocationInWorkerSuppressesResult() {
        val t = login()
        val c = coordinator(action = { core.revokeAll() })
        val link = PairingBridge(core, VerifiedTools(c, { true }, { now })).bind(6) {}
        val r = invoke(link, t.access)
        assertEquals(1, observed.size)
        assertFalse(r.first)
        assertFalse(r.second.contains("5"))
    }

    @Test fun expiryCancellationAndRotationDuringReviewAreFinal() {
        val t = login()
        val c = coordinator()
        var step = 0
        lateinit var activeLink: app.fds.relay.RelayV3Handler
        val link = PairingBridge(core, VerifiedTools(c, {
            when (++step) {
                1 -> now += 90000
                2 -> c.cancelAll()
                3 -> checkNotNull(activeLink.oauth("token", JSONObject().put("client_id", id).put("grant_type", "refresh_token").put("refresh_token", t.refresh).put("resource", resource), resource, 6).takeIf { it.getBoolean("ok") })
            }
            true
        }, { now })).bind(6) {}
        activeLink = link
        repeat(3) { assertFalse(invoke(link, t.access, "request-$it").first) }
        assertEquals(3, step)
        assertTrue(observed.isEmpty())
    }

    @Test fun revokeAfterGuardBeforeExecutionFailsClosed() {
        val t = login()
        var prepared = false
        val c = coordinator(before = { prepared = true; core.revokeAll() })
        val link = PairingBridge(core, VerifiedTools(c, { true }, { now })).bind(6) {}
        assertFalse(invoke(link, t.access).first)
        assertTrue(prepared)
        assertTrue(observed.isEmpty())
    }

    @Test fun offlineTransportUsesBoundDispatcherAndOnlyReturnsNumber() {
        val t = login()
        val sent = mutableListOf<JSONObject>()
        val device = "a".repeat(32)
        val origin = "https://relay.example"
        val ui = PairingBridge(core, VerifiedTools(coordinator(), { true }, { now }))
        val transport = app.fds.relay.RelayV3Transport(origin, ui, sign = { _, _ -> "sig" },
            spki = { "test" }, deviceId = { device }, exec = { it.run() }, later = { _, _ -> })
        fun feed(m: JSONObject) = transport.handle({ sent.add(JSONObject(it)) }, { error("close") }, device, m.toString())
        feed(JSONObject().put("type", "challenge").put("device", device)
            .put("origin", origin).put("nonce", "n".repeat(43)))
        feed(JSONObject().put("type", "welcome").put("gen", 6))
        val msg = JSONObject().put("type","call").put("id","c1").put("gen",6).put("tool","fds_call")
            .put("args",wire()).put("auth",t.access).put("resource",resource)
        feed(msg)
        val result = sent.last()
        assertTrue(result.getBoolean("ok"))
        assertEquals("5", result.getString("text"))
        assertEquals("c1", result.getString("id"))
        assertEquals(6, result.getInt("gen"))
        assertFalse(result.toString().contains(t.access))
        assertFalse(result.toString().contains("private"))
        feed(msg)
        assertFalse(sent.last().getBoolean("ok"))
        ui.revokeAll()
        feed(msg.put("id","c2"))
        assertFalse(sent.last().getBoolean("ok"))
        assertEquals(1, observed.size)
        transport.stop()
    }

    @Test fun defaultBridgeStillRejectsEvenValidCalculator() {
        val t = login()
        val link = PairingBridge(core).bind(6) {}
        assertFalse(invoke(link, t.access).first)
        assertTrue(observed.isEmpty())
    }

    @Test fun sameGenerationReconnectDuringReviewInvalidatesOriginal() {
        val t = login()
        lateinit var ui: PairingBridge
        ui = PairingBridge(core, VerifiedTools(coordinator(), { ui.bind(6) {}; true }, { now }))
        val link = ui.bind(6) {}
        assertFalse(invoke(link, t.access).first)
        assertTrue(observed.isEmpty())
    }
}
