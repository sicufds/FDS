package app.fds.core.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URL

/**
 * 接入 AI 时的“试一下”：发一句最短的话，看钥匙、余额、模型名、网络有没有问题，
 * 失败时用大白话说清楚是哪一步的问题。
 */
object AiCheck {
    class Result(val ok: Boolean, val ms: Long, val message: String)

    /** 服务商的“标签”，帮新手挑：国内能不能直接用、要不要充值等。 */
    fun tags(id: String): List<String> = when (id) {
        "deepseek" -> listOf("推荐新手", "国内直连", "便宜", "需充值")
        "kimi" -> listOf("国内直连", "需充值")
        "zhipu" -> listOf("国内直连", "有免费模型")
        "qwen" -> listOf("国内直连", "新用户常有免费额度")
        "siliconflow" -> listOf("国内直连", "模型多")
        "gemini" -> listOf("需国际网络")
        "openai", "anthropic" -> listOf("需国际网络", "需海外支付")
        else -> emptyList()
    }

    /** 把服务商返回的错误翻译成人话。 */
    fun explain(code: Int, body: String): String {
        val raw = try {
            val o = Json.parseToJsonElement(body).jsonObject
            val e = o["error"]
            when (e) {
                is JsonObject -> (e["message"] as? JsonPrimitive)?.contentOrNull ?: ""
                is JsonPrimitive -> e.contentOrNull ?: ""
                else -> (o["message"] as? JsonPrimitive)?.contentOrNull ?: ""
            }
        } catch (ex: Exception) { "" }
        val low = (raw + " " + body.take(300)).lowercase()
        val why = when {
            code == 401 || low.contains("invalid api key") || low.contains("incorrect api key") || low.contains("authentication") ->
                "密钥不对：可能复制少了几个字，或者已删除。回官网重新创建一把再粘贴"
            code == 402 || low.contains("insufficient") || low.contains("balance") || low.contains("quota") || low.contains("余额") ->
                "账户余额不足或免费额度用完了：去官网充一点钱（几块钱就够试很久）"
            code == 404 || low.contains("model") && (low.contains("not exist") || low.contains("not found") || low.contains("does not")) ->
                "模型名不对：这家服务商没有这个模型。去“模型”里换成官网列出的模型名"
            code == 429 -> "请求太频繁或者额度到上限了，等一会儿再试"
            code == 403 -> "没有权限：可能需要实名认证，或者这个地区不能用"
            code >= 500 -> "服务商那边暂时出问题了，请稍后重试"
            else -> "服务商拒绝了请求"
        }
        return why + " [$code]" + if (raw.isNotBlank()) "：" + raw.take(160) else ""
    }

    /** 聊天接口地址 → 列模型的地址（…/chat/completions → …/models；Claude 用自己的）。 */
    fun modelsUrl(chatUrl: String, openAiStyle: Boolean): String =
        if (!openAiStyle) "https://api.anthropic.com/v1/models"
        else chatUrl.trim().trimEnd('/').removeSuffix("/chat/completions") + "/models"

    /** 只留能聊天的模型：去掉向量、语音、画图、审核这类；按名字排好。 */
    fun chatModels(ids: List<String>): List<String> {
        val skip = listOf("embed", "tts", "whisper", "audio", "image", "dall-e", "rerank", "moderation", "speech", "vision-preview", "imagen", "veo", "aqa", "transcribe")
        return ids.map { it.removePrefix("models/") }
            .filter { id -> skip.none { id.lowercase().contains(it) } }
            .distinct().sorted()
    }

    /** 从返回里取出模型名（data[].id 或 models[].name）。 */
    fun parseModelIds(body: String): List<String> = try {
        val o = Json.parseToJsonElement(body).jsonObject
        val arr = (o["data"] ?: o["models"]) as? kotlinx.serialization.json.JsonArray
        arr?.mapNotNull { e ->
            val m = e as? JsonObject ?: return@mapNotNull null
            ((m["id"] ?: m["name"]) as? JsonPrimitive)?.contentOrNull
        } ?: emptyList()
    } catch (e: Exception) { emptyList() }

    class Models(val ok: Boolean, val ids: List<String>, val message: String)

    /** 用钥匙去问这家有哪些模型；顺便检查钥匙对不对。 */
    fun listModels(chatUrl: String, key: String, openAiStyle: Boolean): Models {
        val c = try { URL(modelsUrl(chatUrl, openAiStyle)).openConnection() as HttpURLConnection } catch (e: Exception) {
            return Models(false, emptyList(), "接口地址不对")
        }
        try {
            c.connectTimeout = 20_000
            c.readTimeout = 30_000
            if (openAiStyle) c.setRequestProperty("Authorization", "Bearer $key")
            else { c.setRequestProperty("x-api-key", key); c.setRequestProperty("anthropic-version", "2023-06-01") }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
            if (code !in 200..299) return Models(false, emptyList(), explain(code, text))
            val ids = chatModels(parseModelIds(text))
            return Models(true, ids, if (ids.isEmpty()) "密钥能用，但这家没列出模型，请自己填模型名" else "密钥能用，找到 " + ids.size + " 个模型")
        } catch (e: java.net.UnknownHostException) {
            return Models(false, emptyList(), "无法连接服务商：手机没网，或者这家在国内需要国际网络")
        } catch (e: java.net.SocketTimeoutException) {
            return Models(false, emptyList(), "等太久没回应：网络慢，或者这家在国内需要国际网络")
        } catch (e: Exception) {
            return Models(false, emptyList(), "没连上：" + (e.message ?: e.javaClass.simpleName))
        } finally {
            c.disconnect()
        }
    }

    /** 发一句“只回复 OK”。url 是完整的接口地址。 */
    fun ping(url: String, key: String, model: String, openAiStyle: Boolean): Result {
        val start = System.currentTimeMillis()
        val c = try { URL(url).openConnection() as HttpURLConnection } catch (e: Exception) {
            return Result(false, 0, "接口地址不对：$url")
        }
        try {
            c.requestMethod = "POST"
            c.connectTimeout = 20_000
            c.readTimeout = 60_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            val body = if (openAiStyle) {
                c.setRequestProperty("Authorization", "Bearer $key")
                buildJsonObject {
                    put("model", model)
                    put("max_tokens", 8)
                    put("messages", buildJsonArray { add(buildJsonObject { put("role", "user"); put("content", "只回复 OK") }) })
                }
            } else {
                c.setRequestProperty("x-api-key", key)
                c.setRequestProperty("anthropic-version", "2023-06-01")
                buildJsonObject {
                    put("model", model)
                    put("max_tokens", 8)
                    put("messages", buildJsonArray { add(buildJsonObject { put("role", "user"); put("content", "只回复 OK") }) })
                }
            }
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
            val ms = System.currentTimeMillis() - start
            if (code in 200..299) return Result(true, ms, "能用！回复用了 " + String.format("%.1f", ms / 1000.0) + " 秒。这次测试只花了几十个字的额度")
            return Result(false, ms, explain(code, text))
        } catch (e: java.net.UnknownHostException) {
            return Result(false, 0, "无法连接服务商：手机没网，或者这家在国内需要国际网络")
        } catch (e: java.net.SocketTimeoutException) {
            return Result(false, 0, "等太久没回应：网络慢，或者这家在国内需要国际网络")
        } catch (e: Exception) {
            return Result(false, 0, "没连上：" + (e.message ?: e.javaClass.simpleName))
        } finally {
            c.disconnect()
        }
    }
}
