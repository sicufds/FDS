package app.fds.relay.pair

import android.content.Context
import app.fds.relay.ExternalPairing
import app.fds.relay.RelayV3
import app.fds.relay.RelayV3Handler
import app.fds.update.SensitiveConfirm
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.io.File

/** Pairing only by default. No legacy fallback. */
internal class PairingBridge(private val core: PairingCore, private val tools: VerifiedTools? = null) : ExternalPairing, RelayV3Handler {
    @Volatile private var current: Channel? = null
    override val enabled get() = true // installed adapter remains revocable offline

    @Synchronized override fun bind(gen: Int, emit: (String) -> Unit): RelayV3Handler =
        Channel(core.open(gen.toLong()), emit).also { current = it }

    override fun oauth(kind: String, data: JSONObject, resource: String, gen: Int) = RelayV3.NOT_READY
    override fun call(tool: String, args: JSONObject, auth: String, resource: String, gen: Int) =
        false to "工具授权尚未启用"

    private fun JSONObject.str(k: String) = opt(k) as? String ?: error("invalid_request")
    private fun reject(error: String, status: Int = 400) =
        JSONObject().put("ok", false).put("error", error).put("status", status)

    private inner class Channel(val session: PairingCore.Session, val emit: (String) -> Unit) : RelayV3Handler {
        override fun disconnected() = synchronized(this@PairingBridge) {
            core.close(session)
            if (current === this) current = null
        }
        override fun call(tool: String, args: JSONObject, auth: String, resource: String, gen: Int): Pair<Boolean, String> {
            if (session.gen != gen.toLong() || core.verify(session, auth, resource) == null)
                return false to "身份无效"
            return false to "工具授权尚未启用"
        }

        private val seen = HashSet<String>()

        override fun dispatch(id: String, tool: String, args: JSONObject, auth: String, resource: String,
                              gen: Int, respond: (app.fds.relay.RelayReply) -> Unit) {
            fun refuse(why: String) = respond(app.fds.relay.RelayReply(false, why))
            if (current !== this || session.gen != gen.toLong() || tools == null ||
                !id.matches(Regex("[a-zA-Z0-9._:-]{1,128}"))) return refuse("未授权")
            val lease = core.lease(session, auth, resource) ?: return refuse("身份无效")
            if (!synchronized(seen) { seen.size < 4096 && seen.add(id) })
                return refuse("请求重复或需重新连接")
            tools.dispatch(lease, resource, gen, id, tool, args, respond)
        }

        override fun oauth(kind: String, data: JSONObject, resource: String, gen: Int): JSONObject {
            if (session.gen != gen.toLong() || resource != core.resource || current !== this)
                return reject("invalid_target")
            val ok = JSONObject().put("ok", true)
            return try {
                when (kind) {
                    "register" -> {
                        val uris = data.getJSONArray("redirect_uris")
                        require(uris.length() in 1..5)
                        val id = core.register(session, data.str("client_name"),
                            List(uris.length()) { uris.get(it) as String }) ?: return reject("invalid_client_metadata")
                        ok.put("client_id", id)
                    }
                    "submit" -> {
                        val t = data.getJSONObject("txn")
                        require(t.str("response_type") == "code" && t.str("code_challenge_method") == "S256")
                        val tx = PairingCore.Txn(t.str("client_id"), t.str("redirect_uri"), t.str("code_challenge"),
                            t.str("resource"), t.str("state"), t.str("scope"))
                        val id = core.submit(session, data.str("code"), tx) ?: return reject("access_denied")
                        ok.put("pending", id)
                    }
                    "token" -> {
                        val grant = data.str("grant_type")
                        require(grant.isNotBlank())
                        if (grant != "authorization_code" && grant != "refresh_token")
                            return reject("unsupported_grant_type")
                        val audience = data.str("resource")
                        val client = data.str("client_id")
                        val tokens = when (grant) {
                            "authorization_code" -> core.exchange(session, data.str("code"), client,
                                data.str("redirect_uri"), data.str("code_verifier"), audience)
                            else -> core.refresh(session, data.str("refresh_token"), client, audience)
                        } ?: return reject("invalid_grant")
                        ok.put("token", JSONObject().put("token_type", "Bearer").put("access_token", tokens.access)
                            .put("refresh_token", tokens.refresh).put("expires_in", 900).put("scope", PairingCore.SCOPE))
                    }
                    "verify" -> if (core.verify(session, data.str("token"), data.str("resource")) != null)
                        ok else reject("invalid_token", 401)
                    else -> reject("invalid_request")
                }
            } catch (_: Exception) { reject("invalid_request") }
        }
    }

    override fun newCode(): Pair<String, Long>? {
        val c = current ?: return null
        return runCatching { core.newCode(c.session) to (System.currentTimeMillis() + 120000) }.getOrNull()
    }
    override fun codeActive(value: String) = runCatching { core.codeActive(value) }.getOrDefault(false)
    override fun cancelCode() = core.cancelCode()
    override fun connections() = core.connections().map {
        ExternalPairing.Conn(it.id, it.name, it.created, it.last)
    }
    override fun pending() = listOfNotNull(core.pending()?.let {
        ExternalPairing.Pending(it.id, it.name, URI(it.txn.redirect).rawAuthority, it.txn.scope)
    })

    override fun approve(context: Context, pendingId: String, onResult: (String) -> Unit) {
        val (body, action) = prepareApproval(pendingId) ?: run { onResult("请求已失效"); return }
        SensitiveConfirm.request(context, "允许外部 AI 配对", body, action, onResult)
    }

    // Capture the original channel and request together. decide() checks both again
    // when the authenticated action runs, including expiry and single consumption.
    private fun prepareApproval(pendingId: String): Pair<String, () -> String>? {
        val c = current ?: return null
        val p = runCatching { core.pending() }.getOrNull() ?: return null
        if (p.id != pendingId || current !== c) return null
        val body = "对方自称「" + p.name + "」（未经核实）\n回调站点 " + URI(p.txn.redirect).rawAuthority +
            "\n配对只证明身份，不授予任何工具权限。"
        return body to {
            finish(c, p.id, true)
            "已批准，等待对方兑换"
        }
    }

    private fun finish(c: Channel, id: String, approve: Boolean) {
        val d = core.decide(c.session, id, approve) ?: error("配对已失效")
        fun escape(v: String) = URLEncoder.encode(v, "UTF-8")
        val url = d.txn.redirect
        val tail = if (d.code != null) "code=" + escape(d.code) else "error=access_denied"
        val location = url + "?" + tail + "&state=" + escape(d.txn.state)
        c.emit(JSONObject().put("type", "oauth_event").put("op", if (approve) "approved" else "denied")
            .put("pending", id).put("gen", c.session.gen).put("location", location).toString())
    }

    override fun deny(pendingId: String) { current?.let { runCatching { finish(it, pendingId, false) } } }
    override fun revoke(id: String) = core.revoke(id)
    override fun revokeAll() = core.revokeAll()

    companion object {
        /** Construct once on an IO thread. The host must pin the resource to its own device and Relay. */
        fun create(ctx: Context, resource: String, tools: VerifiedTools? = null): PairingBridge {
            fun sync(dir: File) {
                val fd = android.system.Os.open(dir.path, android.system.OsConstants.O_RDONLY, 0)
                try { android.system.Os.fsync(fd) } finally { android.system.Os.close(fd) }
            }
            require(resource.endsWith("/mcp-v3/" + app.fds.relay.DeviceTrustKey.deviceId()))
            val base = ctx.applicationContext.noBackupFilesDir
            // 每个中转站单独一份配对记录：换中转站时旧记录（resource 不同）会让内核拒绝启动
            val host = URI(resource).host.orEmpty().filter { it.isLetterOrDigit() || it == '-' || it == '.' }
            val dir = File(base, if (host.startsWith("fds-relay-test.")) "relay-v3" else "relay-v3-" + host)
            if (!dir.exists()) { check(dir.mkdir()); sync(base) }
            return PairingBridge(PairingCore(resource, PairingStore(dir, ::sync),
                note = { s -> try { (ctx.applicationContext as app.fds.FdsApp).log.add("【AI 连接】$s") } catch (_: Exception) { } }), tools)
        }
    }
}
