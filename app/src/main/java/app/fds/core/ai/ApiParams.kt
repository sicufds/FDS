package app.fds.core.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 1.9.211：智能体「开发者模式」里用户自己配的 API 参数。
 * 任务开始时生成不可变快照，随模型连接传进去（没有全局变量，不会串到别的任务）。
 * 只改发给模型的请求参数，不碰工具权限（权限在执行层）。
 * 「其他参数」按白名单：只收采样类参数；路由、留存、外部工具、消息、以及上面单独的几项一律不收。
 */
object ApiParams {
    data class P(
        val model: String? = null,
        val temperature: Double? = null,
        val topP: Double? = null,
        val maxTokens: Int? = null,
        val extra: JsonObject? = null
    )

    /** OpenAI 兼容接口允许的其他参数。 */
    val ALLOWED_OPENAI = setOf("seed", "stop", "presence_penalty", "frequency_penalty", "top_k", "min_p", "repetition_penalty")
    /** Anthropic 接口允许的其他参数。 */
    val ALLOWED_ANTHROPIC = setOf("top_k", "stop_sequences")

    fun allowed(anthropic: Boolean) = if (anthropic) ALLOWED_ANTHROPIC else ALLOWED_OPENAI

    private fun num(v: JsonElement): Double? = (v as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()
    private fun strList(v: JsonElement): Boolean = when (v) {
        is JsonPrimitive -> v.isString && v.content.length <= 100
        is kotlinx.serialization.json.JsonArray -> v.size in 1..4 && v.all { it is JsonPrimitive && it.isString && it.content.length <= 100 }
        else -> false
    }

    /** 值的类型和范围。 */
    fun valueOk(k: String, v: JsonElement): Boolean = when (k) {
        "seed" -> num(v)?.let { it == Math.floor(it) && it >= 0 && it <= 4294967295.0 } == true
        "stop", "stop_sequences" -> strList(v) && (k == "stop" || v is kotlinx.serialization.json.JsonArray)
        "presence_penalty", "frequency_penalty" -> num(v)?.let { it in -2.0..2.0 } == true
        "top_k" -> num(v)?.let { it == Math.floor(it) && it in 1.0..1000.0 } == true
        "min_p" -> num(v)?.let { it in 0.0..1.0 } == true
        "repetition_penalty" -> num(v)?.let { it > 0.0 && it <= 2.0 } == true
        else -> false
    }

    fun apply(body: JsonObject, p: P, anthropic: Boolean = false): JsonObject {
        val m = LinkedHashMap<String, JsonElement>(body)
        val ok = allowed(anthropic)
        p.extra?.forEach { (k, v) -> if (k in ok && valueOk(k, v)) m[k] = v }
        p.model?.trim()?.takeIf { it.isNotEmpty() }?.let { m["model"] = JsonPrimitive(it) }
        p.temperature?.let { m["temperature"] = JsonPrimitive(it) }
        p.topP?.let { m["top_p"] = JsonPrimitive(it) }
        p.maxTokens?.let { m["max_tokens"] = JsonPrimitive(it) }
        return JsonObject(m)
    }

    /** 保存前检查：返回要告诉用户的问题（空 = 没问题）。 */
    fun problems(temperature: String, topP: String, maxTokens: String, extra: String, anthropic: Boolean): List<String> {
        val out = ArrayList<String>()
        if (temperature.isNotBlank() && temperature.trim().toDoubleOrNull()?.let { it in 0.0..2.0 } != true) out.add("temperature 要在 0 到 2 之间")
        if (topP.isNotBlank() && topP.trim().toDoubleOrNull()?.let { it > 0.0 && it <= 1.0 } != true) out.add("top_p 要大于 0、不超过 1")
        if (maxTokens.isNotBlank() && maxTokens.trim().toIntOrNull()?.let { it in 1..1_000_000 } != true) out.add("最大输出要是正整数")
        if (extra.isNotBlank()) {
            val o = try { Json.parseToJsonElement(extra.trim()) as? JsonObject } catch (e: Exception) { null }
            if (o == null) out.add("其他参数不是 JSON 对象")
            else {
                val bad = o.keys - allowed(anthropic)
                if (bad.isNotEmpty()) out.add("其他参数里这些不支持：" + bad.joinToString("、") + "（可用：" + allowed(anthropic).joinToString("、") + "）")
                val badV = o.filter { (k, v) -> k in allowed(anthropic) && !valueOk(k, v) }.keys
                if (badV.isNotEmpty()) out.add("这些参数的值不对：" + badV.joinToString("、"))
            }
        }
        return out
    }

    /** 从设置里的文字转成参数；空或不合法的就是「用默认」。 */
    fun parse(model: String, temperature: String, topP: String, maxTokens: String, extra: String): P = P(
        model.trim().takeIf { it.isNotEmpty() },
        temperature.trim().toDoubleOrNull()?.takeIf { it in 0.0..2.0 },
        topP.trim().toDoubleOrNull()?.takeIf { it > 0.0 && it <= 1.0 },
        maxTokens.trim().toIntOrNull()?.takeIf { it in 1..1_000_000 },
        extra.trim().takeIf { it.startsWith("{") }?.let { try { Json.parseToJsonElement(it) as? JsonObject } catch (e: Exception) { null } }
    )
}
