package app.fds.relay

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Relay v3 的手机侧连接（Claude 负责：只管连接、握手签名、消息收发）。
 * 鉴权和执行由安全主管的 PairingCore / RequestContext 接在 [Handler] 上；没接之前一律拒绝。
 * 协议见 docs/RELAY-PAIRING-PROTOCOL.md 和 tests/relay-v3-draft。默认不启动。
 */
object RelayV3 {
    private val B64 = Base64.getUrlEncoder().withoutPadding()

    /** deviceId = base64url(SHA-256(SPKI)) 前 32 位，和 Relay 一致。 */
    fun deviceId(spki: ByteArray): String = B64.encodeToString(MessageDigest.getInstance("SHA-256").digest(spki)).take(32)

    fun helloInput(deviceId: String, origin: String, nonce: String): ByteArray =
        ("FDS-RELAY-v3\n" + deviceId + "\n" + origin + "\n" + nonce).toByteArray(Charsets.UTF_8)

    /** wss://域名/phone-v3/<deviceId>；origin 必须是 https 且只有域名。 */
    fun phoneUrl(origin: String, deviceId: String): String? {
        val u = try { java.net.URI(origin) } catch (e: Exception) { return null }
        if (u.scheme != "https" || u.host.isNullOrEmpty() || u.userInfo != null || (u.rawPath ?: "").let { it.isNotEmpty() && it != "/" } ||
            u.rawQuery != null || u.rawFragment != null || !Regex("[A-Za-z0-9_-]{32}").matches(deviceId)) return null
        return "wss://" + u.host + (if (u.port > 0) ":" + u.port else "") + "/phone-v3/" + deviceId
    }

    /** 收到的 challenge 是不是发给这台手机、这个域名的（不对就不签）。 */
    fun challengeOk(m: JSONObject, deviceId: String, origin: String): Boolean =
        m.optString("type") == "challenge" && m.optString("device") == deviceId && m.optString("origin") == origin &&
            Regex("[A-Za-z0-9_-]{43}").matches(m.optString("nonce"))

    /** 回复外层：带上 requestId 和当前会话代次。 */
    fun reply(requestId: String, gen: Int, body: JSONObject): JSONObject {
        val o = JSONObject(body.toString())
        o.put("type", "reply").put("requestId", requestId).put("gen", gen)
        return o
    }

    private val IMAGE_TYPES = setOf("image/png", "image/jpeg")
    fun result(id: String, gen: Int, r: RelayReply): JSONObject =
        JSONObject().put("type", "result").put("id", id).put("gen", gen).put("ok", r.ok).put("text", r.text).also {
            if (r.ok && r.image != null && r.mime in IMAGE_TYPES && r.image.length <= 900_000) it.put("image", r.image).put("mime", r.mime)
        }

    val NOT_READY: JSONObject get() = JSONObject().put("ok", false).put("error", "temporarily_unavailable")
        .put("text", "手机尚未启用新的连接方式。").put("status", 503)
}

/** 一次调用的回复。image 是 base64 图片，只放进单独字段，不混进文字。 */
data class RelayReply(val ok: Boolean, val text: String, val image: String? = null, val mime: String? = null) {
    override fun toString() = "RelayReply(ok=$ok, text=${text.length}, image=${image?.length ?: 0})"
}

/** 由安全主管接线：验证、授权、执行。没接时用 [RelayV3Transport.Reject]。 */
interface RelayV3Handler {
    /** Each welcome gets a new identity, even when a restarted hub reuses gen. */
    fun bind(gen: Int, emit: (String) -> Unit): RelayV3Handler = this
    fun disconnected() {}
    // The production adapter rechecks the exact access record at the send boundary.
    fun dispatch(id: String, tool: String, args: JSONObject, auth: String, resource: String, gen: Int,
                 respond: (RelayReply) -> Unit) {
        val result = call(tool, args, auth, resource, gen)
        respond(RelayReply(result.first, result.second))
    }

    /** kind: register / submit / token / verify。返回发给 Relay 的回复内容（ok、以及各类字段）。 */
    fun oauth(kind: String, data: JSONObject, resource: String, gen: Int): JSONObject
    /** 工具调用：auth 是外部客户端的凭证，必须先验证。返回 (ok, text)。 */
    fun call(tool: String, args: JSONObject, auth: String, resource: String, gen: Int): Pair<Boolean, String>
}

/** 其他手机的设备通道，和外部 AI 共用这一条连接。这些方法都在传输的锁里调用，不能等待。 */
interface RelayV3Link {
    fun online(text: (String) -> Unit, bytes: (ByteArray) -> Unit, gen: Int)
    fun offline()
    fun frame(b: ByteArray)
    fun slot(slot: String, ok: Boolean)
}

class RelayV3Transport(
    private val origin: String,
    private val handler: RelayV3Handler = Reject,
    private val link: RelayV3Link? = null,
    private val sign: (origin: String, nonce: String) -> String = { o, n -> DeviceTrustKey.signRelayHello(o, n) },
    private val spki: () -> String = { DeviceTrustKey.publicKey() },
    private val deviceId: () -> String = { DeviceTrustKey.deviceId() },
    private val onState: (String) -> Unit = {},
    /** 把工作交给后台线程（测试时可以直接同步跑）。 */
    private val exec: (Runnable) -> Unit = { r -> SHARED.execute(r) },
    /** 延迟重连（测试时可以替换）。 */
    private val later: (Long, Runnable) -> Unit = { ms, r -> TIMER.schedule(r, ms, TimeUnit.MILLISECONDS) }
) {
    companion object {
        private val SHARED = java.util.concurrent.Executors.newSingleThreadExecutor()
        /** 从开始连到握手完成最多等多久、问一声最多等多久、连着时隔多久问一次。 */
        internal const val HANDSHAKE_MS = 30_000L; internal const val PONG_MS = 10_000L; internal const val PROBE_MS = 3 * 60_000L
        private val TIMER = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
    }
    object Reject : RelayV3Handler {
        override fun oauth(kind: String, data: JSONObject, resource: String, gen: Int) = RelayV3.NOT_READY
        override fun call(tool: String, args: JSONObject, auth: String, resource: String, gen: Int) = false to "手机尚未启用新的连接方式。"
    }

    private val client = OkHttpClient.Builder().pingInterval(30, TimeUnit.SECONDS).build()
    @Volatile private var ws: WebSocket? = null
    @Volatile private var gen = 0
    @Volatile private var stopped = false
    @Volatile var connected = false
        private set
    @Volatile private var failures = 0

    @Volatile private var channel: RelayV3Handler? = null
    @Volatile private var attempt = Any()
    private var signed = false
    private var waitingRetry = false
    /** 等着回的那一次心跳；空 = 没有在等。 */
    private var probing: Any? = null

    private fun invalidate() {
        attempt = Any()
        connected = false
        probing = null
        signed = false
        gen = 0
        channel?.disconnected()
        channel = null
        link?.offline()
    }

    @Synchronized fun start() {
        waitingRetry = false
        invalidate()
        ws?.cancel()
        val key = attempt
        stopped = false
        // 到时间还没走完握手就重来。以前没有这个时限：通道开了却等不到对方答复，会一直停在那里，打开 FDS 也不再连
        later(HANDSHAKE_MS, Runnable { giveUp(key) { !connected } })
        // 系统密钥库偶尔会出错。以前这里抛出去，重连就此停住
        val id = try { deviceId() } catch (_: Exception) { lost("无法读取本机密钥"); return }
        val url = RelayV3.phoneUrl(origin, id) ?: run { onState("地址不对"); return }
        ws = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                synchronized(this@RelayV3Transport) {
                    if (key !== attempt || stopped) return
                    handle({ check(webSocket.send(it)) }, { code -> webSocket.close(code, "") }, id, text)
                }
            }
            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
                synchronized(this@RelayV3Transport) { if (key === attempt && !stopped && connected) link?.frame(bytes.toByteArray()) }
            }
            // 对方主动断开：马上当作断线处理。不接这个回调的话，界面会一直显示「已连上」，要等心跳超时才发现
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                dropped(key, "已断开（$code）")
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { dropped(key, "已断开（$code）") }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { dropped(key, "无法连接") }
        })
    }

    /** 这一条确实不行了（[bad]）：掐掉，走正常的断线重连。 */
    private fun giveUp(key: Any, bad: () -> Boolean) = synchronized(this) {
        if (key === attempt && !stopped && !waitingRetry && bad()) { val old = ws; lost("连接无响应"); try { old?.cancel() } catch (_: Exception) { } }
    }

    /**
     * 问中转站一声，确认它那边还认这条连接。系统层的心跳是离手机最近的节点回的，中转站丢了这条连接也照样回，
     * 界面于是一直显示「已连接」，外部 AI 却看到手机不在线。
     */
    @Synchronized internal fun probe(send: (String) -> Boolean = { ws?.send(it) == true }) {
        if (stopped || !connected || probing != null) return
        val key = attempt; val mine = Any(); probing = mine
        if (!send("{\"type\":\"ping\"}")) { giveUp(key) { true }; return }
        later(PONG_MS, Runnable { giveUp(key) { probing === mine } })
    }
    private fun keepAsking(key: Any) { later(PROBE_MS, Runnable { if (key === attempt && !stopped) { probe(); keepAsking(key) } }) }

    /** 断线：旧代次作废，按 2、4、8……最多 60 秒后重连（用户停掉的不重连）。 */
    @Synchronized private fun dropped(key: Any, why: String) {
        if (key === attempt) lost(why)
    }

    @Synchronized internal fun lost(why: String) {
        invalidate()
        val key = attempt
        onState(why)
        if (stopped) return
        waitingRetry = true
        val wait = RelayLogic.backoffSeconds(failures++) * 1000
        later(wait, Runnable { synchronized(this) { if (!stopped && key === attempt) start() } })
    }

    /** 网络恢复、闹钟叫醒或用户打开 FDS：正在等下一次重试的话，不等了，立刻连；显示已连接的，核实一次；正在连的，由时限管。 */
    @Synchronized fun nudge() {
        if (stopped) return
        if (connected) { probe(); return }
        if (!waitingRetry) return
        failures = 0
        start()
    }

    @Synchronized fun stop() {
        stopped = true
        waitingRetry = false
        invalidate()
        try { ws?.close(1000, "bye") } catch (e: Exception) { }
        ws = null
    }

    @Synchronized internal fun handle(send: (String) -> Unit, close: (Int) -> Unit, id: String, text: String) {
        if (stopped) return
        val key = attempt
        val m = try { JSONObject(text) } catch (e: Exception) { return }
        when (m.optString("type")) {
            "challenge" -> {
                // 只签发给本机、本域名的挑战
                if (signed || !RelayV3.challengeOk(m, id, origin)) { close(4002); return }
                val sig = try { sign(origin, m.getString("nonce")) } catch (e: Exception) { close(4003); return }
                signed = true
                send(JSONObject().put("type", "hello").put("spki", spki()).put("sig", sig).toString())
            }
            "welcome" -> {
                val g = m.opt("gen") as? Int ?: 0
                if (!signed || connected || g <= 0) { close(4002); return }
                channel = try {
                    handler.bind(g) { payload ->
                        synchronized(this) {
                            check(key === attempt && connected && g == gen)
                            send(payload)
                        }
                    }
                } catch (_: Exception) { close(4003); return }
                gen = g
                connected = true
                failures = 0
                onState("已连接")
                keepAsking(key)
                val socket = ws
                link?.online({ t -> synchronized(this) { check(key === attempt && connected && g == gen); send(t) } },
                    { b -> synchronized(this) { check(key === attempt && connected && g == gen && socket?.send(okio.ByteString.of(*b)) == true) } }, g)
            }
            "pong" -> if (connected) probing = null
            "link_slot" -> if (connected && m.optInt("gen") == gen) link?.slot(m.optString("slot"), m.optBoolean("ok"))
            "oauth" -> {
                if (!connected || m.optInt("gen") != gen) return
                val rid = m.optString("requestId")
                val g = gen
                val bound = channel ?: return
                exec(Runnable {
                    if (key !== attempt || !connected || gen != g) return@Runnable
                    val body = try { bound.oauth(m.optString("kind"), m.optJSONObject("data") ?: JSONObject(), m.optString("resource"), g) }
                        catch (e: Exception) { RelayV3.NOT_READY }
                    if (key === attempt && connected && g == gen) send(RelayV3.reply(rid, g, body).toString())
                })
            }
            "call" -> {
                if (!connected || m.optInt("gen") != gen) return
                val cid = m.opt("id") as? String ?: return
                if (cid.isBlank() || cid.length > 128 || m.opt("gen") != gen) return
                val g = gen
                val bound = channel ?: return
                exec(Runnable {
                    if (key !== attempt || !connected || gen != g) return@Runnable
                    var replied = false
                    fun respond(r: RelayReply) {
                        if (!replied && key === attempt && connected && g == gen) {
                            replied = true
                            send(RelayV3.result(cid, g, r).toString())
                        }
                    }
                    try {
                        bound.dispatch(cid, m.optString("tool"), m.optJSONObject("args") ?: JSONObject(),
                            m.optString("auth"), m.optString("resource"), g, ::respond)
                    } catch (_: Exception) { if (!replied) respond(RelayReply(false, "调用未完成")) }
                })
            }
        }
    }
}
