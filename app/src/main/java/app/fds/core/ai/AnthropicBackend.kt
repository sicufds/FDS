package app.fds.core.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Claude's own "Messages" API, which is shaped differently from the OpenAI-style one. This class translates:
 * the rest of FDS keeps speaking OpenAI-style messages, and only this class knows Claude's format.
 * The API key is only sent in the x-api-key header to this one address and is never logged.
 */
class AnthropicBackend(
    private val apiKey: String,
    private val model: String,
    internal val endpoint: String = "https://api.anthropic.com/v1/messages",
    private val params: ApiParams.P = ApiParams.P()
) : ChatBackend {

    override fun complete(messages: JsonArray, tools: JsonArray): JsonObject {
        val system = StringBuilder()
        val out = ArrayList<JsonObject>()
        var pendingResults = ArrayList<JsonObject>()

        fun flushResults() {
            if (pendingResults.isNotEmpty()) {
                out.add(buildJsonObject {
                    put("role", "user")
                    put("content", JsonArray(pendingResults))
                })
                pendingResults = ArrayList()
            }
        }

        for (el in messages) {
            val m = el as? JsonObject ?: continue
            val role = (m["role"] as? JsonPrimitive)?.contentOrNull ?: continue
            val content = (m["content"] as? JsonPrimitive)?.contentOrNull ?: ""
            when (role) {
                "system" -> {
                    if (system.isNotEmpty()) system.append("\n\n")
                    system.append(content)
                }
                "user" -> {
                    flushResults()
                    out.add(buildJsonObject { put("role", "user"); put("content", content) })
                }
                "assistant" -> {
                    flushResults()
                    val calls = m["tool_calls"] as? JsonArray
                    if (calls == null || calls.isEmpty()) {
                        if (content.isNotBlank()) out.add(buildJsonObject { put("role", "assistant"); put("content", content) })
                    } else {
                        out.add(buildJsonObject {
                            put("role", "assistant")
                            put("content", buildJsonArray {
                                if (content.isNotBlank()) add(buildJsonObject { put("type", "text"); put("text", content) })
                                for (c in calls) {
                                    val call = c as? JsonObject ?: continue
                                    val f = call["function"] as? JsonObject ?: continue
                                    val args: JsonElement = try {
                                        Json.parseToJsonElement(
                                            (f["arguments"] as? JsonPrimitive)?.contentOrNull?.ifBlank { "{}" } ?: "{}"
                                        )
                                    } catch (e: Exception) {
                                        JsonObject(emptyMap())
                                    }
                                    add(buildJsonObject {
                                        put("type", "tool_use")
                                        put("id", (call["id"] as? JsonPrimitive)?.contentOrNull ?: "")
                                        put("name", (f["name"] as? JsonPrimitive)?.contentOrNull ?: "")
                                        put("input", args)
                                    })
                                }
                            })
                        })
                    }
                }
                "tool" -> pendingResults.add(buildJsonObject {
                    put("type", "tool_result")
                    put("tool_use_id", (m["tool_call_id"] as? JsonPrimitive)?.contentOrNull ?: "")
                    put("content", content)
                })
            }
        }
        flushResults()

        val body = ApiParams.apply(buildJsonObject {
            put("model", model)
            put("max_tokens", 8192)
            // 固定的规则放在最前面并打上缓存标记：同一任务的后续每一步，这部分按缓存价计费
            if (system.isNotEmpty()) put("system", buildJsonArray {
                add(buildJsonObject {
                    put("type", "text"); put("text", system.toString())
                    put("cache_control", buildJsonObject { put("type", "ephemeral") })
                })
            })
            put("messages", JsonArray(out))
            if (tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    for ((ti, t) in tools.withIndex()) {
                        val f = (t as? JsonObject)?.get("function") as? JsonObject ?: continue
                        add(buildJsonObject {
                            put("name", (f["name"] as? JsonPrimitive)?.contentOrNull ?: "")
                            put("description", (f["description"] as? JsonPrimitive)?.contentOrNull ?: "")
                            put("input_schema", f["parameters"] ?: buildJsonObject { put("type", "object") })
                            if (ti == tools.size - 1) put("cache_control", buildJsonObject { put("type", "ephemeral") })
                        })
                    }
                })
            }
        }, params, anthropic = true)

        if (!streamOff) {
            try { return streamReply(body) } catch (e: StreamFallback) { streamOff = true }
        }
        val conn = URL(endpoint).openConnection() as HttpURLConnection
        current = conn
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 90_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("x-api-key", apiKey)
            conn.setRequestProperty("anthropic-version", "2023-06-01")
            app.fds.core.cage.NotificationDelivery.beforeWrite(conn)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

            val code = conn.responseCode
            if (code !in 200..299) {
                val detail = try {
                    conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }?.take(300) ?: ""
                } catch (e: Exception) {
                    ""
                }
                if (Review.hit(code, detail)) throw Review.Refused(Review.ASKED)
                throw IOException(explain(code) + (if (detail.isNotBlank()) "：$detail" else ""))
            }
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            try {
                val root = Json.parseToJsonElement(text).jsonObject
                try {
                    val u = root["usage"] as? JsonObject
                    if (u != null) {
                        fun num(k: String) = (u[k] as? JsonPrimitive)?.longOrNull ?: 0L
                        val read = num("cache_read_input_tokens")
                        app.fds.Usage.record(num("input_tokens") + read + num("cache_creation_input_tokens"), num("output_tokens"), read)
                    }
                } catch (e: Exception) {
                }
                if (Review.ended((root["stop_reason"] as? JsonPrimitive)?.contentOrNull)) throw Review.Refused(Review.ANSWERED)
                val blocks = root["content"]!!.jsonArray
                val reply = StringBuilder()
                val calls = ArrayList<JsonObject>()
                for (b in blocks) {
                    val block = b as? JsonObject ?: continue
                    when ((block["type"] as? JsonPrimitive)?.contentOrNull) {
                        "text" -> reply.append((block["text"] as? JsonPrimitive)?.contentOrNull ?: "")
                        "tool_use" -> calls.add(buildJsonObject {
                            put("id", (block["id"] as? JsonPrimitive)?.contentOrNull ?: "")
                            put("type", "function")
                            put("function", buildJsonObject {
                                put("name", (block["name"] as? JsonPrimitive)?.contentOrNull ?: "")
                                put("arguments", (block["input"] ?: JsonObject(emptyMap())).toString())
                            })
                        })
                    }
                }
                return buildJsonObject {
                    put("role", "assistant")
                    put("content", reply.toString())
                    if (calls.isNotEmpty()) put("tool_calls", JsonArray(calls))
                }
            } catch (e: Review.Refused) { throw e } catch (e: Exception) {
                throw IOException("AI 返回的内容无法解析")
            }
        } finally {
            conn.disconnect()
            if (current === conn) current = null
        }
    }

    @Volatile
    private var streamOff = false

    private class Blk(val type: String, var id: String = "", var name: String = "", val text: StringBuilder = StringBuilder())

    /** 边收边显示（Claude 的流式格式）：文字一到就交给任务面板；工具调用参数拼完整后一起返回。 */
    private fun streamReply(plain: JsonObject): JsonObject {
        val body = JsonObject(plain.toMutableMap<String, kotlinx.serialization.json.JsonElement>().apply {
            put("stream", JsonPrimitive(true))
        })
        val conn = URL(endpoint).openConnection() as HttpURLConnection
        current = conn
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 90_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "text/event-stream")
            conn.setRequestProperty("x-api-key", apiKey)
            conn.setRequestProperty("anthropic-version", "2023-06-01")
            app.fds.core.cage.NotificationDelivery.beforeWrite(conn)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val detail = try {
                    conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }?.take(300) ?: ""
                } catch (e: Exception) {
                    ""
                }
                // 审核没通过就到此为止：换普通方式再发一次也一样，还多计一次费
                if (Review.hit(code, detail)) throw Review.Refused(Review.ASKED)
                if (code == 400) throw StreamFallback()
                throw IOException(explain(code) + (if (detail.isNotBlank()) "：$detail" else ""))
            }
            if (conn.contentType?.contains("event-stream", ignoreCase = true) != true) throw StreamFallback()
            val blocks = java.util.TreeMap<Int, Blk>()
            val reply = StringBuilder()
            var inTok = 0L
            var readTok = 0L
            var createTok = 0L
            var outTok = 0L
            var streamError = ""
            var finish: String? = null
            Sse.read(conn.inputStream) { event, data ->
                val o = try { Json.parseToJsonElement(data).jsonObject } catch (e: Exception) { null }
                if (o != null) {
                    fun num(u: JsonObject?, k: String) = (u?.get(k) as? JsonPrimitive)?.longOrNull ?: 0L
                    val idx = (o["index"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
                    when (event.ifEmpty { (o["type"] as? JsonPrimitive)?.contentOrNull ?: "" }) {
                        "message_start" -> {
                            val u = (o["message"] as? JsonObject)?.get("usage") as? JsonObject
                            inTok = num(u, "input_tokens"); readTok = num(u, "cache_read_input_tokens")
                            createTok = num(u, "cache_creation_input_tokens"); outTok = num(u, "output_tokens")
                        }
                        "content_block_start" -> {
                            val b = o["content_block"] as? JsonObject
                            val blk = Blk((b?.get("type") as? JsonPrimitive)?.contentOrNull ?: "")
                            blk.id = (b?.get("id") as? JsonPrimitive)?.contentOrNull ?: ""
                            blk.name = (b?.get("name") as? JsonPrimitive)?.contentOrNull ?: ""
                            blocks[idx] = blk
                            // 1.9.11：这一步要调工具，前面的话不是给用户的回答，不再显示在气泡里
                            if (blk.type == "tool_use") try { app.fds.TaskConsole.setPartial("") } catch (x: Throwable) { }
                        }
                        "content_block_delta" -> {
                            val d = o["delta"] as? JsonObject
                            val blk = blocks[idx]
                            if (blk != null && d != null) {
                                (d["text"] as? JsonPrimitive)?.contentOrNull?.let {
                                    blk.text.append(it)
                                    if (blk.type == "text") {
                                        reply.append(it)
                                        if (blocks.values.none { b -> b.type == "tool_use" }) try { app.fds.TaskConsole.setPartial(reply.takeLast(4000).toString()) } catch (x: Throwable) { }
                                    }
                                }
                                (d["partial_json"] as? JsonPrimitive)?.contentOrNull?.let { blk.text.append(it) }
                            }
                        }
                        "message_delta" -> {
                            ((o["delta"] as? JsonObject)?.get("stop_reason") as? JsonPrimitive)?.contentOrNull?.let { finish = it }
                            val n = num(o["usage"] as? JsonObject, "output_tokens")
                            if (n > 0) outTok = n
                        }
                        "error" -> streamError = ((o["error"] as? JsonObject)?.get("message") as? JsonPrimitive)?.contentOrNull ?: "服务商中途报错"
                    }
                }
            }
            if (streamError.isNotEmpty()) throw IOException("AI 中途出错：" + streamError.take(120))
            try { app.fds.Usage.record(inTok + readTok + createTok, outTok, readTok) } catch (e: Exception) { }
            if (Review.ended(finish)) { try { app.fds.TaskConsole.setPartial("") } catch (x: Throwable) { }; throw Review.Refused(Review.ANSWERED) }
            val calls = ArrayList<JsonObject>()
            for ((_, b) in blocks) {
                if (b.type == "tool_use") calls.add(buildJsonObject {
                    put("id", b.id)
                    put("type", "function")
                    put("function", buildJsonObject {
                        put("name", b.name)
                        put("arguments", b.text.toString().ifBlank { "{}" })
                    })
                })
            }
            if (reply.isEmpty() && calls.isEmpty()) throw IOException("AI 未返回内容")
            return buildJsonObject {
                put("role", "assistant")
                put("content", reply.toString())
                if (calls.isNotEmpty()) put("tool_calls", JsonArray(calls))
            }
        } finally {
            conn.disconnect()
            if (current === conn) current = null
        }
    }

    @Volatile
    private var current: HttpURLConnection? = null

    override fun abort() {
        try { current?.disconnect() } catch (e: Exception) { }
    }

    private fun explain(code: Int): String = when (code) {
        400 -> "请求格式有误（400），可能是模型名称错误"
        401 -> "API Key 无效（401）"
        403 -> "没有权限使用这个模型（403）"
        404 -> "模型不存在（404）"
        429 -> "请求过于频繁（429）"
        529 -> "服务繁忙，请稍后重试（529）"
        else -> "服务器返回错误（$code）"
    }
}
