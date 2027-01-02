package app.fds.core.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.add
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * DeepSeek's chat API (OpenAI-compatible). The API key is only ever sent in the
 * Authorization header to this one address; it is never logged or put in error text.
 */
class DeepSeekBackend(
    private val apiKey: String,
    private val model: String,
    internal val endpoint: String = "https://api.deepseek.com/chat/completions",
    private val sendThinkingOff: Boolean = true,
    /** 1.9.211：任务开始时的参数快照（不可变），不会串到别的任务 */
    private val params: ApiParams.P = ApiParams.P()
) : ChatBackend {
    /** 用户这次发来的图（data: 开头），随他那条消息一起发。空 = 没有图。 */
    @Volatile internal var images: List<String> = emptyList()
    /** 那条消息里一定有的字，用来认出是哪一条；认不出就放进最后一条用户消息。 */
    @Volatile internal var imagesIn: String = ""

    override fun complete(messages: JsonArray, tools: JsonArray): JsonObject = try { send(messages, tools) } catch (e: IOException) {
        // 服务商哪天不认这个参数了，就不带它再发一次，别因此用不了
        if (!sendThinkingOff || safetyOff || e is Review.Refused || "safety_check" !in e.message.orEmpty()) throw e
        safetyOff = true; send(messages, tools)
    }

    private fun send(messages: JsonArray, tools: JsonArray): JsonObject {
        val body = ApiParams.apply(buildJsonObject {
            put("model", model)
            put("messages", withImages(messages, images, imagesIn))
            if (tools.isNotEmpty()) put("tools", tools)
            // Thinking is turned off so replies stay simple (no extra reasoning fields to pass back).
            // (Only DeepSeek understands this field; other services may reject it.)
            if (sendThinkingOff) put("thinking", buildJsonObject { put("type", "disabled") })
            // 内容审核等级：low 是官方提供的最低一级，没有关闭的选项（api-docs.deepseek.com/guides/safety）
            if (sendThinkingOff && !safetyOff) put("safety_check", buildJsonObject { put("level", "low") })
            put("stream", false)
        }, params)
        if (!streamOff) {
            try { return streamReply(body) } catch (e: StreamFallback) { streamOff = true }
        }
        val conn = URL(endpoint).openConnection() as HttpURLConnection
        current = conn
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 60_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Authorization", "Bearer $apiKey")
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
                        val cached = num("prompt_cache_hit_tokens").takeIf { it > 0 }
                            ?: ((u["prompt_tokens_details"] as? JsonObject)?.get("cached_tokens") as? JsonPrimitive)?.longOrNull ?: 0L
                        app.fds.Usage.record(num("prompt_tokens"), num("completion_tokens"), cached)
                    }
                } catch (e: Exception) {
                }
                val choice = root["choices"]!!.jsonArray[0].jsonObject
                if (Review.ended((choice["finish_reason"] as? JsonPrimitive)?.contentOrNull)) throw Review.Refused(Review.ANSWERED)
                return choice["message"]!!.jsonObject
            } catch (e: Review.Refused) { throw e } catch (e: Exception) {
                throw IOException("AI 返回的内容无法解析")
            }
        } finally {
            conn.disconnect()
            if (current === conn) current = null
        }
    }

    companion object {
        /** 图片只能放在用户的消息里，其他消息原样不动。 */
        internal fun withImages(all: JsonArray, images: List<String>, mark: String): JsonArray {
            if (images.isEmpty()) return all
            fun text(e: JsonElement) = (e as? JsonObject)?.takeIf { (it["role"] as? JsonPrimitive)?.contentOrNull == "user" }?.let { (it["content"] as? JsonPrimitive)?.contentOrNull }
            val at = all.indexOfLast { e -> text(e)?.let { mark.isNotEmpty() && mark in it } == true }.takeIf { it >= 0 } ?: all.indexOfLast { text(it) != null }
            if (at < 0) return all
            return JsonArray(all.mapIndexed { i, e -> if (i != at) e else JsonObject((e as JsonObject) + ("content" to buildJsonArray {
                add(buildJsonObject { put("type", "text"); put("text", text(e)!!) })
                for (u in images) add(buildJsonObject { put("type", "image_url"); put("image_url", buildJsonObject { put("url", u) }) })
            })) })
        }
    }

    @Volatile
    private var streamOff = false
    @Volatile
    private var safetyOff = false

    private class Call(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder())

    /** 边收边显示：文字一到就交给任务面板；工具调用的参数拼完整后一起返回。 */
    private fun streamReply(plain: JsonObject): JsonObject {
        val body = JsonObject(plain.toMutableMap<String, JsonElement>().apply {
            put("stream", JsonPrimitive(true))
            put("stream_options", buildJsonObject { put("include_usage", true) })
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
            conn.setRequestProperty("Authorization", "Bearer $apiKey")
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
            val content = StringBuilder()
            val calls = java.util.TreeMap<Int, Call>()
            var usage: JsonObject? = null
            var sawCall = false
            var finish: String? = null
            Sse.read(conn.inputStream) { _, data ->
                if (data.trim() != "[DONE]") {
                    val o = try { Json.parseToJsonElement(data).jsonObject } catch (e: Exception) { null }
                    if (o != null) {
                        (o["usage"] as? JsonObject)?.let { usage = it }
                        val choice = (o["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
                        (choice?.get("finish_reason") as? JsonPrimitive)?.contentOrNull?.let { finish = it }
                        val delta = choice?.get("delta") as? JsonObject
                        if (delta != null) {
                            (delta["content"] as? JsonPrimitive)?.contentOrNull?.let {
                                content.append(it)
                                // 1.9.10：对话页边想边出字；这一步要调工具时不显示（那不是给用户的回答）
                                if (!sawCall) try { app.fds.TaskConsole.setPartial(content.takeLast(4000).toString()) } catch (x: Throwable) { }
                            }
                            if (!sawCall && delta["tool_calls"] is JsonArray) {
                                sawCall = true
                                try { app.fds.TaskConsole.setPartial("") } catch (x: Throwable) { }
                            }
                            (delta["tool_calls"] as? JsonArray)?.forEach { el ->
                                val tc = el as? JsonObject
                                if (tc != null) {
                                    val idx = (tc["index"] as? JsonPrimitive)?.intOrNull ?: 0
                                    val c = calls.getOrPut(idx) { Call() }
                                    (tc["id"] as? JsonPrimitive)?.contentOrNull?.let { if (it.isNotEmpty()) c.id = it }
                                    val f = tc["function"] as? JsonObject
                                    (f?.get("name") as? JsonPrimitive)?.contentOrNull?.let { c.name += it }
                                    (f?.get("arguments") as? JsonPrimitive)?.contentOrNull?.let { c.args.append(it) }
                                }
                            }
                        }
                    }
                }
            }
            try {
                val u = usage
                if (u != null) {
                    fun num(k: String) = (u[k] as? JsonPrimitive)?.longOrNull ?: 0L
                    val cached = num("prompt_cache_hit_tokens").takeIf { it > 0 }
                        ?: ((u["prompt_tokens_details"] as? JsonObject)?.get("cached_tokens") as? JsonPrimitive)?.longOrNull ?: 0L
                    app.fds.Usage.record(num("prompt_tokens"), num("completion_tokens"), cached)
                }
            } catch (e: Exception) {
            }
            // 被撤回的回答不能留在屏幕上，里面的工具调用也不执行
            if (Review.ended(finish)) { try { app.fds.TaskConsole.setPartial("") } catch (x: Throwable) { }; throw Review.Refused(Review.ANSWERED) }
            if (content.isEmpty() && calls.isEmpty()) throw IOException("AI 没有返回内容")
            return buildJsonObject {
                put("role", "assistant")
                put("content", content.toString())
                if (calls.isNotEmpty()) put("tool_calls", buildJsonArray {
                    for ((i, c) in calls) {
                        add(buildJsonObject {
                            put("id", c.id.ifEmpty { "call_$i" })
                            put("type", "function")
                            put("function", buildJsonObject {
                                put("name", c.name)
                                put("arguments", c.args.toString().ifBlank { "{}" })
                            })
                        })
                    }
                })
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
        402 -> "账户余额不足（402）"
        404 -> "地址或模型不存在（404）"
        429 -> "请求过于频繁（429）"
        else -> "服务器返回错误（$code）"
    }
}
