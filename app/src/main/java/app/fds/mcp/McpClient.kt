package app.fds.mcp

import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * 连别人的 MCP 服务（Streamable HTTP）：握手、列工具、用工具。只做这三件。
 * 服务反过来要我们做的事（采样、问用户、列文件夹）一律不接。返回的内容当资料，不当指令。
 */
internal class McpClient(private val post: Post) {
    class Reply(val status: Int, val type: String, val session: String?, val body: InputStream, val close: () -> Unit)
    fun interface Post { /** 发一段 JSON。session、version 有就带在头里。 */ fun send(json: String, session: String?, version: String?): Reply }
    class Failed(message: String, val lost: Boolean = false) : Exception(message)

    data class Remote(val name: String, val about: String, val schema: JsonObject)

    private var session: String? = null
    private var version: String? = null
    private var next = 0
    var title = ""; private set

    private fun ask(method: String, params: JsonObject): JsonObject {
        val id = ++next
        val r = post.send(buildJsonObject { put("jsonrpc", "2.0"); put("id", id); put("method", method); put("params", params) }.toString(), session, version)
        try {
            if (r.status != 200) throw refused(r)
            r.session?.let { session = it }
            val o = (if (r.type.startsWith("text/event-stream")) event(r.body, id) else one(bounded(r.body).decodeToString(), id)) ?: throw Failed("服务未返回结果")
            (o["error"] as? JsonObject)?.let { e -> throw Failed("服务说：" + ((e["message"] as? JsonPrimitive)?.contentOrNull ?: "发生错误").take(500)) }
            return o["result"] as? JsonObject ?: throw Failed("服务的答复不符合 MCP 的写法")
        } finally { r.close() }
    }

    private fun refused(r: Reply): Failed = when (r.status) {
        401, 403 -> Failed("服务拒绝访问（${r.status}）：令牌错误、已过期，或需要网页登录。FDS 目前仅支持令牌方式")
        404 -> if (session != null) Failed("本次连接已过期", lost = true) else Failed("这个地址上没有 MCP 服务（404）。地址一般以 /mcp 结尾")
        405, 406 -> Failed("这个地址不接受现在的 MCP 连接方式（${r.status}）。以 /sse 结尾的是旧式地址，问问有没有 /mcp 的")
        429 -> Failed("用得过多，服务让等一会儿再试（429）")
        in 300..399 -> Failed("服务要转到其他地址，没有跟过去。请填它最后的地址")
        else -> Failed("服务出错（${r.status}）")
    }

    /** 开头的握手。只能先做这个。 */
    fun open() {
        val r = ask("initialize", buildJsonObject { put("protocolVersion", VERSIONS.first()); put("capabilities", JsonObject(emptyMap())); put("clientInfo", buildJsonObject { put("name", "FDS"); put("version", "1") }) })
        val v = (r["protocolVersion"] as? JsonPrimitive)?.contentOrNull.orEmpty(); if (v !in VERSIONS) throw Failed("服务用的 MCP 版本（${v.take(20)}）FDS 还不认识")
        version = v; val info = r["serverInfo"] as? JsonObject; title = ((info?.get("title") ?: info?.get("name")) as? JsonPrimitive)?.contentOrNull.orEmpty().replace(Regex("\\s+"), " ").trim().take(40)
        val done = post.send(buildJsonObject { put("jsonrpc", "2.0"); put("method", "notifications/initialized") }.toString(), session, version); try { if (done.status !in 200..299) throw refused(done) } finally { done.close() }
    }

    fun tools(): List<Remote> {
        val out = ArrayList<Remote>(); var cursor: String? = null
        for (page in 0 until 10) {
            val r = ask("tools/list", buildJsonObject { cursor?.let { put("cursor", it) } })
            for (t in (r["tools"] as? JsonArray).orEmpty()) { val o = t as? JsonObject ?: continue; val name = (o["name"] as? JsonPrimitive)?.contentOrNull ?: continue
                out.add(Remote(name, ((o["description"] ?: o["title"]) as? JsonPrimitive)?.contentOrNull.orEmpty(), o["inputSchema"] as? JsonObject ?: JsonObject(emptyMap()))) }
            cursor = (r["nextCursor"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() } ?: break
            if (out.size >= MAX_TOOLS) break
        }
        return out.take(MAX_TOOLS)
    }

    fun call(name: String, args: JsonObject): JsonObject = ask("tools/call", buildJsonObject { put("name", name); put("arguments", args) })

    companion object {
        val VERSIONS = listOf("2025-06-18", "2025-11-25", "2025-03-26")
        const val MAX_TOOLS = 200
        const val MAX_BODY = 16 * 1024 * 1024

        private fun bounded(i: InputStream): ByteArray { val o = ByteArrayOutputStream(); val b = ByteArray(16384)
            while (true) { val n = i.read(b); if (n < 0) return o.toByteArray(); o.write(b, 0, n); if (o.size() > MAX_BODY) throw Failed("服务返回内容过大，未接收") } }

        /** 是不是对这一问的答复。编号有的服务会写成文字。 */
        private fun one(text: String, id: Int): JsonObject? {
            val e = try { Json.parseToJsonElement(text) } catch (_: Exception) { throw Failed("服务给的不是 JSON，这个地址可能不是 MCP 服务") }
            if (e !is JsonObject && e !is JsonArray) throw Failed("服务给的不是 JSON，这个地址可能不是 MCP 服务")
            return ((e as? JsonArray)?.toList() ?: listOf(e)).mapNotNull { it as? JsonObject }.firstOrNull { o -> o["method"] == null && (o["id"] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() } == id }
        }

        /** 从事件流里等到这一问的答复就收手，其他通知略过。 */
        private fun event(i: InputStream, id: Int): JsonObject? {
            val buf = ByteArrayOutputStream(); val data = StringBuilder(); var total = 0; val chunk = ByteArray(8192)
            fun flush(): JsonObject? { if (data.isEmpty()) return null; val t = data.toString(); data.setLength(0); return try { one(t, id) } catch (_: Failed) { null } }
            fun take(line: String): JsonObject? { if (line.isEmpty()) return flush(); if (line.startsWith("data:")) { if (data.isNotEmpty()) data.append('\n'); data.append(line.substring(5).removePrefix(" ")) }; return null }
            while (true) {
                val n = i.read(chunk); if (n < 0) { if (buf.size() > 0) take(buf.toString("UTF-8").trimEnd('\r'))?.let { return it }; return flush() }
                total += n; if (total > MAX_BODY) throw Failed("服务返回内容过大，未接收")
                for (k in 0 until n) if (chunk[k] == '\n'.code.toByte()) { val l = buf.toString("UTF-8").trimEnd('\r'); buf.reset(); take(l)?.let { return it } } else buf.write(chunk[k].toInt())
            }
        }
    }
}
