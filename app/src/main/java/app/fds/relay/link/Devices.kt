package app.fds.relay.link

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.AtomicFile
import app.fds.core.cage.Cage
import app.fds.AgentGrants
import app.fds.BuildConfig
import app.fds.CageAccess
import app.fds.Principals
import app.fds.core.ai.KeyVault
import app.fds.relay.DeviceTrustKey
import app.fds.relay.RelayV3Link
import app.fds.relay.pair.PairingHost
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.*
import okhttp3.*

/**
 * 我的设备：本人的几台手机互相派活（docs/DEVICE-LINK.md）。
 * 控制端和被控端的记录分开存，一台手机可以两样都是。没配对过时不产生任何网络连接。
 */
internal object Devices {
    /** 「允许其他手机控制这台」的开关，在本机设置里，AI 改不了。 */
    const val KEY = "link_host"
    /** 由 RelayService 提供；服务没在跑时为空。 */
    @Volatile var runner: ((String, String, String, JsonObject, () -> Boolean) -> LinkHost.Done)? = null

    private val dice = SecureRandom()
    private val random: (Int) -> ByteArray = { ByteArray(it).also(dice::nextBytes) }
    private fun dir(c: Context) = File(c.applicationContext.noBackupFilesDir, "links").apply { mkdirs() }

    // ---- 落盘：写完并同步之后才算数，失败就抛出 ----

    private fun read(f: File): JsonObject? = if (!f.exists() && !File(f.path + ".bak").exists() && !File(f.path + ".new").exists()) null else Json.parseToJsonElement(AtomicFile(f).readFully().decodeToString()).jsonObject
    private fun write(f: File, o: JsonObject) { val a = AtomicFile(f); val s = a.startWrite(); try { s.write(o.toString().toByteArray()); a.finishWrite(s) } catch (e: Exception) { a.failWrite(s); throw e }; check(read(f) == o) { "写入失败" } }
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
    private class Rows(private val f: File) : LinkRegistry.Store {
        override fun load() = read(f)?.getValue("rows")?.jsonArray.orEmpty().map { e -> val o = e.jsonObject
            LinkRegistry.Row(o.s("id"), o.s("pin"), o.s("name"), LinkRegistry.State.valueOf(o.s("state")), o.s("created").toLong(), o.s("last").toLong(), o.getValue("extra").jsonObject.mapValues { it.value.jsonPrimitive.content }) }
        override fun save(rows: List<LinkRegistry.Row>) = write(f, buildJsonObject { put("rows", buildJsonArray { for (r in rows) add(buildJsonObject { put("id", r.id); put("pin", r.pin); put("name", r.name); put("state", r.state.name)
            put("created", r.created); put("last", r.last); put("extra", JsonObject(r.extra.mapValues { JsonPrimitive(it.value) })) }) }) })
    }
    private class Steps(private val f: File) : StepLedger.Store {
        override fun load() = read(f)?.let { o -> StepLedger.Book(o.s("floor").toLong(), o.getValue("steps").jsonArray.map { e -> val s = e.jsonObject; StepLedger.Step(s.s("seq").toLong(), s.s("digest"), StepLedger.State.valueOf(s.s("state")), s.s("partial") == "true") }) } ?: StepLedger.Book()
        override fun save(book: StepLedger.Book) = write(f, buildJsonObject { put("floor", book.floor); put("steps", buildJsonArray { for (s in book.steps) add(buildJsonObject { put("seq", s.seq); put("digest", s.digest); put("state", s.state.name); put("partial", s.partial) }) }) })
    }

    // ---- 这台手机 ----

    fun name(c: Context) = LinkHost.clean((try { Settings.Global.getString(c.contentResolver, Settings.Global.DEVICE_NAME) } catch (_: Exception) { null })?.takeIf { it.isNotBlank() } ?: Build.MODEL).ifEmpty { "手机" }
    private val model get() = Build.MANUFACTURER + " " + Build.MODEL

    // ---- 被控端 ----

    @Volatile private var who: LinkRegistry? = null
    @Volatile var broken = false
        private set
    @Synchronized private fun hosts(c: Context): LinkRegistry? = who ?: try { LinkRegistry(Rows(File(dir(c), "controllers.json")), System::currentTimeMillis).also { who = it; broken = false } } catch (_: Exception) { broken = true; null }
    /** 能控制这台手机的设备。权限判断每一步都会问，所以只读内存。 */
    fun controllers(c: Context): List<LinkRegistry.Row> = hosts(c)?.all().orEmpty()

    @Volatile private var made: LinkHost? = null
    val current: LinkHost? get() = made
    /** 记录损坏时返回空：不影响外部 AI 的连接，页面上会说明。 */
    @Synchronized fun host(c: Context): RelayV3Link? {
        val app = c.applicationContext; val reg = hosts(app) ?: return null
        val h = made ?: try { LinkKeys.create(LinkKeys.EXECUTOR); LinkHost(reg, { id -> StepLedger(Steps(File(dir(app), "steps-$id.json"))) }, object : LinkHost.Runner {
            override fun run(link: String, name: String, tool: String, args: JsonObject, stopped: () -> Boolean) = runner?.invoke(link, name, tool, args, stopped) ?: LinkHost.Done(false, "对方手机的 FDS 连接服务未运行，请在对方手机上打开 FDS 后重试。")
            override fun generation(link: String) = Principals.deviceId(link).let { CageAccess.generation(it) to CageAccess.snapshot(app, it, provider = Cage.PAIRED) }
        }, { DeviceTrustKey.deviceId() }, { name(app) }, model, BuildConfig.VERSION_NAME, Build.VERSION.SDK_INT,
            { pairing, ok -> LinkTls(false, LinkKeys.EXECUTOR, if (pairing) LinkTls.PAIRING else LinkTls.DAILY, ok) }, { LinkKeys.pin(LinkKeys.EXECUTOR)!! }, random, System::currentTimeMillis) { id -> cleared(app, id) }.also { made = it } } catch (_: Exception) { return null }
        return object : RelayV3Link {
            override fun online(text: (String) -> Unit, bytes: (ByteArray) -> Unit, gen: Int) = h.online(Up(text, bytes, gen))
            override fun offline() = h.offline()
            override fun frame(b: ByteArray) = h.frame(b)
            override fun slot(slot: String, ok: Boolean) = h.slotReply(slot, ok)
        }
    }
    /** 名字和接口里的方法区分开，免得转发时叫到自己。 */
    private class Up(private val say: (String) -> Unit, private val push: (ByteArray) -> Unit, private val gen: Int) : LinkHost.Net {
        override fun text(type: String, build: JsonObjectBuilder.() -> Unit) = say(buildJsonObject { put("type", type); put("gen", gen); build() }.toString())
        override fun bytes(b: ByteArray) = push(b)
    }
    private fun cleared(c: Context, id: String) { val s = Principals.deviceId(id); Principals.remove(c, s); AgentGrants.all(c).filter { it.agent == s }.forEach { AgentGrants.remove(c, it.agent, it.tool) }; AtomicFile(File(dir(c), "steps-$id.json")).delete() }
    /** 撤销一台控制端：不依赖网络，立刻生效。 */
    fun revoke(c: Context, id: String) { val h = made; if (h != null) h.revoke(id) else { hosts(c)?.remove(id); cleared(c, id) } }
    fun allow(c: Context, on: Boolean) { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().putBoolean(KEY, on).commit(); if (!on) made?.cancelOffer(); PairingHost.sync(c) }
    /** 记录损坏时从头来：旧的配对全部作废。 */
    @Synchronized fun startOver(c: Context) { val f = File(dir(c), "controllers.json"); AtomicFile(f).delete(); dir(c).listFiles().orEmpty().filter { it.name.startsWith("steps-") }.forEach { it.delete() }; try { LinkKeys.delete(LinkKeys.EXECUTOR) } catch (_: Exception) { }; who = null; made = null; broken = false; if (PairingHost.devices(c)) { allow(c, false); allow(c, true) } }

    // ---- 控制端 ----

    @Volatile private var mine: LinkRegistry? = null
    @Volatile private var phone: LinkClient? = null
    @Synchronized private fun targetsOf(c: Context): LinkRegistry? = mine ?: try { LinkRegistry(Rows(File(dir(c), "targets.json")), System::currentTimeMillis).also { mine = it } } catch (_: Exception) { null }
    /** 这台手机能控制的设备。 */
    fun targets(c: Context): List<LinkRegistry.Row> = targetsOf(c)?.all().orEmpty()
    private fun counterFile(c: Context, id: String) = File(dir(c), "count-$id.json")
    @Synchronized fun client(c: Context): LinkClient {
        val app = c.applicationContext; phone?.let { return it }
        val counters = java.util.concurrent.ConcurrentHashMap<String, StepCounter>()
        return LinkClient(targetsOf(app) ?: throw LinkClient.Offline("设备记录损坏，请到「我的设备」里重新配对"), { id -> counters.computeIfAbsent(id) { val f = counterFile(app, id)
            // 配对成功时就写下 0，之后读不到说明丢了，不能从头再数
            StepCounter({ read(f)?.s("n")?.toLong() ?: throw LinkClient.Offline("步骤记录丢失，请重新配对该设备") }) { n -> write(f, buildJsonObject { put("n", n) }) } } },
            { id -> KeyVault(app).load("link_$id") }, Dial, { alias, pairing, ok -> LinkTls(true, alias, if (pairing) LinkTls.PAIRING else LinkTls.DAILY, ok) }, { name(app) }, model, BuildConfig.VERSION_NAME, Build.VERSION.SDK_INT).also { phone = it }
    }
    /** 用配对码连另一台手机。阻塞的部分在 [LinkClient.Joining.dial]。 */
    fun join(c: Context): LinkClient.Joining {
        val app = c.applicationContext; val alias = LinkKeys.newAlias(random); val pin = LinkKeys.create(alias)
        return client(app).Joining(alias, pin, random, System::currentTimeMillis) { row, tag ->
            try { check(row.extra["device"] != DeviceTrustKey.deviceId()); write(counterFile(app, row.id), buildJsonObject { put("n", 0) }); KeyVault(app).save(tag, "link_${row.id}") } catch (e: Exception) { targetsOf(app)?.remove(row.id); throw e }
        }
    }
    /** 没配成的那把钥匙不留。 */
    fun discard(c: Context) { val keep = targets(c).mapNotNull { it.extra["alias"] }.toSet(); try { LinkKeys.sweep(keep) } catch (_: Exception) { } }
    fun remove(c: Context, id: String) { val r = targets(c).firstOrNull { it.id == id }; phone?.drop(id); targetsOf(c)?.remove(id); KeyVault(c).clear("link_$id"); AtomicFile(counterFile(c, id)).delete(); r?.extra?.get("alias")?.let { try { LinkKeys.delete(it) } catch (_: Exception) { } } }
    fun forgetTargets(c: Context) { AtomicFile(File(dir(c), "targets.json")).delete(); mine = null; phone = null; discard(c) }
    val targetsBroken: (Context) -> Boolean = { targetsOf(it) == null }

    fun isConnected(id: String) = phone?.connected(id) == true

    /** 过一会儿没再用就断开。 */
    fun restLater() { TIMER.schedule({ try { phone?.rest() } catch (_: Exception) { } }, 185, TimeUnit.SECONDS) }
    private val TIMER = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "fds-link-rest").apply { isDaemon = true } }

    internal fun dialPaired(c: Context, row: LinkRegistry.Row, got: (ByteArray) -> Unit, gone: (String) -> Unit): LinkClient.Wire {
        val active = requireNotNull(targetsOf(c)?.active(row.id))
        check(active.pin == row.pin)
        val tag = requireNotNull(KeyVault(c.applicationContext).load("link_${active.id}"))
        return Dial.dial("/link/" + active.extra.getValue("device"), tag, got, gone)
    }

    private object Dial : LinkClient.Dialer {
        private val http = OkHttpClient.Builder().pingInterval(25, TimeUnit.SECONDS).connectTimeout(10, TimeUnit.SECONDS).build()
        override fun dial(path: String, tag: String?, got: (ByteArray) -> Unit, gone: (String) -> Unit): LinkClient.Wire {
            val open = CountDownLatch(1); var why: String? = null; val pair = path.startsWith("/link-pair/")
            val req = Request.Builder().url("https://" + PairingHost.TEST_HOST + path).apply { if (tag != null) header("Authorization", "FDS-Link $tag") }.build()
            val ws = http.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) = open.countDown()
                override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) = got(bytes.toByteArray())
                override fun onMessage(webSocket: WebSocket, text: String) { webSocket.close(4002, null) }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); gone(if (code == 4000) "对方手机已断开连接" else "连接断开") }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    why = when (response?.code) { 401 -> "对方手机未识别本机，可能已撤销配对"; 404 -> if (pair) "配对码不对，或已过期" else "中转站还不支持"; 503 -> "对方手机不在线。请在对方手机上打开 FDS，确认「允许其他手机控制本机」已开启"; 429 -> "请求过于频繁或服务繁忙，请在一分钟后重试"; else -> when (t) {
                        is java.net.UnknownHostException -> "无法解析中转站地址，请检查 DNS 或换网络"
                        is javax.net.ssl.SSLException -> "中转站加密连接失败，请检查系统时间和网络"
                        is java.net.SocketTimeoutException -> "连接中转站超时，请换网络后用新码重试"
                        else -> response?.code?.let { "中转站连接失败（HTTP $it）" } ?: "无法连接中转站，请检查网络"
                    } }
                    open.countDown(); gone(why!!) }
            })
            if (!try { open.await(20, TimeUnit.SECONDS) } catch (e: InterruptedException) { ws.cancel(); throw e }) { ws.cancel(); throw LinkClient.Offline("无法连接中转站，请检查网络") }
            why?.let { throw LinkClient.Offline(it) }
            return object : LinkClient.Wire { override fun send(b: ByteArray) { if (!ws.send(okio.ByteString.of(*b))) throw LinkTls.Closed("连接断开") }; override fun close() { ws.close(1000, null) } }
        }
    }
}
