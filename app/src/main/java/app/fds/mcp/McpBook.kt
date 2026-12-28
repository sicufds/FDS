package app.fds.mcp

import android.content.Context
import app.fds.core.ai.KeyVault
import app.fds.tools.device.WebHop
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 用户接进来的外部 MCP 服务。只有用户能在设置里加，智能体和插件都不行。
 * 地址和令牌放进加密存储：很多服务把钥匙写在地址里。工具清单在用户加的时候、或按了「更新工具」才读，服务自己改了说明不会悄悄生效。
 */
internal object McpBook {
    /** id：本机编号。host：地址里的网站，权限按它判断。 */
    data class Server(val id: String, val title: String, val host: String, val on: Boolean, val tools: List<McpClient.Remote>)

    const val MAX = 10
    private const val KEY = "mcp_servers"
    val changes = MutableStateFlow(0)
    @Volatile private var all: List<Server>? = null
    private val live = ConcurrentHashMap<String, McpClient>()
    private fun prefs(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    private fun slot(id: String) = "mcp_$id"

    fun list(c: Context): List<Server> = all ?: synchronized(this) { all ?: read(prefs(c).getString(KEY, null).orEmpty()).also { all = it } }
    fun get(c: Context, id: String) = list(c).firstOrNull { it.id == id }
    /** 权限核心按它认出这一步要去哪个网站。还没读过清单时答不出，按对象不明处理。 */
    fun host(id: String): String? = all?.firstOrNull { it.id == id }?.host

    private fun read(text: String): List<Server> = try { (Json.parseToJsonElement(text) as JsonArray).map { x -> val o = x as JsonObject; fun s(k: String) = (o[k] as JsonPrimitive).content
        Server(s("id"), s("title"), s("host"), (o["on"] as JsonPrimitive).booleanOrNull == true, (o["tools"] as JsonArray).map { t -> t as JsonObject; McpClient.Remote((t["name"] as JsonPrimitive).content, (t["about"] as JsonPrimitive).content, t["schema"] as JsonObject) }) } } catch (_: Exception) { emptyList() }
    private fun write(c: Context, l: List<Server>) {
        check(prefs(c).edit().putString(KEY, JsonArray(l.map { s -> buildJsonObject { put("id", s.id); put("title", s.title); put("host", s.host); put("on", s.on)
            put("tools", JsonArray(s.tools.map { t -> buildJsonObject { put("name", t.name); put("about", t.about); put("schema", t.schema) } })) } }).toString()).commit()) { "没有保存，存储空间可能不够" }
        all = l; changes.value++
    }

    /** 地址写得对不对。返回空表示可以。 */
    fun wrong(url: String): String? { val u = try { URL(url.trim()) } catch (_: Exception) { return "地址不对，要写成 https:// 开头的完整地址" }
        return if (u.protocol != "https") "只能用 https:// 开头的地址" else if (u.userInfo != null || u.ref != null) "地址里不能带账号或 #" else if (app.fds.core.cage.CageTarget.host(url.trim()) == null) "地址里的网站名不对" else null }

    /** 令牌可以写成「头的名字: 值」，不写名字就按最常见的 Bearer 发。 */
    fun header(token: String): Pair<String, String>? { val t = token.trim(); if (t.isEmpty()) return null
        val m = Regex("([A-Za-z][A-Za-z0-9-]{0,40}):\\s*(\\S.*)").matchEntire(t)
        return if (m != null) m.groupValues[1] to m.groupValues[2] else "Authorization" to (if (t.startsWith("Bearer ", true)) t else "Bearer $t") }

    /** 只能在后台线程调用。连得上、读得到工具才保存。 */
    fun add(c: Context, url: String, token: String): Server {
        wrong(url)?.let { throw McpClient.Failed(it) }; if (token.any { it == '\n' || it == '\r' }) throw McpClient.Failed("令牌里不能有换行")
        if (list(c).size >= MAX) throw McpClient.Failed("最多接 $MAX 个，先删掉不用的")
        val m = McpClient(poster(url.trim(), token)); m.open(); val tools = keep(m.tools()); if (tools.isEmpty()) throw McpClient.Failed("连上了，但它没有能用的工具")
        val id = java.util.UUID.randomUUID().toString().take(8); val host = URL(url.trim()).host.lowercase()
        KeyVault(c).save(buildJsonObject { put("url", url.trim()); put("token", token.trim()) }.toString(), slot(id))
        return Server(id, m.title.ifEmpty { host }, host, true, tools).also { s -> synchronized(this) { write(c, list(c) + s) }; live[id] = m }
    }
    /** 重新读一遍它有哪些工具。 */
    fun refresh(c: Context, id: String): Server { val s = get(c, id) ?: throw McpClient.Failed("这个服务已经删掉了"); live.remove(id); val tools = keep(client(c, id).tools())
        return s.copy(tools = tools).also { n -> synchronized(this) { write(c, list(c).map { if (it.id == id) it.copy(tools = n.tools) else it }) } } }
    fun put(c: Context, id: String, on: Boolean) = synchronized(this) { write(c, list(c).map { if (it.id == id) it.copy(on = on) else it }); if (!on) live.remove(id) }
    fun remove(c: Context, id: String) = synchronized(this) { write(c, list(c).filter { it.id != id }); KeyVault(c).clear(slot(id)); live.remove(id); Unit }

    private fun keep(l: List<McpClient.Remote>) = l.filter { it.name.length in 1..128 && McpRules.no(it.name, JsonObject(emptyMap())) == null && it.schema.toString().length <= McpRules.MAX_SCHEMA }.map { it.copy(about = it.about.take(1000)) }

    private fun client(c: Context, id: String): McpClient = live[id] ?: run {
        val o = try { Json.parseToJsonElement(KeyVault(c).load(slot(id)).orEmpty()) as JsonObject } catch (_: Exception) { throw McpClient.Failed("读不出它的地址，请删掉重新添加") }
        McpClient(poster((o["url"] as JsonPrimitive).content, (o["token"] as? JsonPrimitive)?.contentOrNull.orEmpty())).also { it.open(); live[id] = it } }

    /** 用一个工具。只有「这次连接过期了」才重来一次：那时服务还没有动手。 */
    fun call(c: Context, id: String, tool: String, args: JsonObject): JsonObject {
        val m = client(c, id)
        return synchronized(m) { try { m.call(tool, args) } catch (e: McpClient.Failed) { if (!e.lost) throw e; live.remove(id, m); client(c, id).call(tool, args) } }
    }

    private fun poster(url: String, token: String) = McpClient.Post { json, session, version ->
        val u = URL(url); WebHop.check(u)
        val h = u.openConnection() as HttpURLConnection
        try {
            h.instanceFollowRedirects = false; h.connectTimeout = 20_000; h.readTimeout = 100_000; h.requestMethod = "POST"; h.doOutput = true
            h.setRequestProperty("Content-Type", "application/json"); h.setRequestProperty("Accept", "application/json, text/event-stream"); h.setRequestProperty("User-Agent", "FDS-Android")
            header(token)?.let { (k, v) -> h.setRequestProperty(k, v) }
            session?.let { h.setRequestProperty("Mcp-Session-Id", it) }; version?.let { h.setRequestProperty("MCP-Protocol-Version", it) }
            h.outputStream.use { it.write(json.toByteArray()) }
            val code = h.responseCode
            McpClient.Reply(code, h.contentType.orEmpty().trim().lowercase(), h.getHeaderField("Mcp-Session-Id"), (if (code < 400) h.inputStream else h.errorStream) ?: ByteArray(0).inputStream()) { h.disconnect() }
        } catch (e: java.net.SocketTimeoutException) { h.disconnect(); throw McpClient.Failed("等了太久没有答复。那边可能已经做了，先确认再决定要不要重来") }
        catch (e: java.io.IOException) { h.disconnect(); throw McpClient.Failed("连不上这个服务（${e.javaClass.simpleName}）。检查网络和地址") }
    }
}
