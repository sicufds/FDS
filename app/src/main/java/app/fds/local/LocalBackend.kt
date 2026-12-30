package app.fds.local

import app.fds.core.ai.ChatBackend
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.IOException

/**
 * Lets the on-device model use FDS tools. Small local models cannot use the cloud "tool calling" format,
 * so the tools are described in plain text and the model answers with <tool_call>{...}</tool_call>
 * (the format Qwen models are trained on). Everything still goes through the same policy and approval as the cloud AI.
 * Only a short list of basic tools is offered, because the model's memory (context) is small.
 */
class LocalBackend(private val llm: LocalLlm) : ChatBackend {

    /** 暂停或停止时立刻中断正在生成的这一步（本地模型一步可能要好几分钟）。 */
    override fun abort() { llm.stopNow() }

    override fun complete(messages: JsonArray, tools: JsonArray): JsonObject {
        val prompt = try { buildPrompt(messages, tools) } catch (e: TooLong) {
            return buildJsonObject { put("role", "assistant"); put("content", e.message.orEmpty()) }
        }
        val text = try {
            llm.generateRaw(prompt)
        } catch (e: Exception) {
            throw IOException(e.message ?: "本地模型出错")
        }
        val calls = ArrayList<JsonObject>()
        for ((index, m) in CALL_RE.findAll(text).withIndex()) {
            val obj = try {
                Json.parseToJsonElement(m.groupValues[1]).jsonObject
            } catch (e: Exception) {
                continue
            }
            val name = (obj["name"] as? JsonPrimitive)?.contentOrNull ?: continue
            val args = obj["arguments"] as? JsonObject ?: JsonObject(emptyMap())
            calls.add(buildJsonObject {
                put("id", "local_" + System.nanoTime() + "_" + index)
                put("type", "function")
                put("function", buildJsonObject {
                    put("name", name)
                    put("arguments", args.toString())
                })
            })
        }
        val content = llm.format.clean(text.replace(CALL_RE, ""))
        return buildJsonObject {
            put("role", "assistant")
            put("content", content)
            if (calls.isNotEmpty()) put("tool_calls", JsonArray(calls.take(1)))
        }
    }

    private class TooLong(message: String) : Exception(message)

    internal fun buildPrompt(messages: JsonArray, tools: JsonArray): String {
        val system = StringBuilder()
        val turns = ArrayList<Pair<String, String>>()
        /** 这次任务里用户自己写的话（原文和中途补充），必须完整交给模型。 */
        val told = LinkedHashSet<Int>()
        for (el in messages) {
            val m = el as? JsonObject ?: continue
            val role = (m["role"] as? JsonPrimitive)?.contentOrNull ?: continue
            val content = (m["content"] as? JsonPrimitive)?.contentOrNull ?: ""
            when (role) {
                "system" -> system.append(content)
                "user" -> { if (!content.startsWith("【FDS")) told.add(turns.size); turns.add("user" to content) }
                "assistant" -> {
                    val sb = StringBuilder(content)
                    (m["tool_calls"] as? JsonArray)?.forEach { c ->
                        val f = (c as? JsonObject)?.get("function") as? JsonObject
                        val n = (f?.get("name") as? JsonPrimitive)?.contentOrNull ?: return@forEach
                        val a = (f["arguments"] as? JsonPrimitive)?.contentOrNull ?: "{}"
                        sb.append("\n<tool_call>{\"name\":\"").append(n).append("\",\"arguments\":").append(a).append("}</tool_call>")
                    }
                    // 没有调用工具的回答是上一轮对话的结尾，再往前的都是旧对话
                    if (m["tool_calls"] == null) told.clear()
                    turns.add("assistant" to sb.toString())
                }
                // Tool results are long (a whole screen): keep them short for the small model.
                "tool" -> turns.add("user" to "<tool_response>\n" + content.take(MAX_RESULT_CHARS) + "\n</tool_response>")
            }
        }
        system.append("\n\n").append(describeTools(tools))

        // 模型能记住的长度有限：用户这次说的话和最新一条必须完整，旧的从最近的开始补，补不下就不带
        val room = MAX_PROMPT_CHARS - system.length
        val keep = java.util.TreeSet<Int>(told).apply { if (turns.isNotEmpty()) add(turns.lastIndex) }
        val need = keep.sumOf { turns[it].second.length }
        if (room < MIN_ROOM) throw TooLong("本地模型可处理的内容长度不足：智能体设定和工具说明已占 ${system.length} 字，上限为 $MAX_PROMPT_CHARS 字。请精简智能体设定，或改用云端模型。")
        if (need > room) throw TooLong("内容过长，本地模型未处理：本次任务共 $need 字，本地模型最多可接收 $room 字。请缩短或分段提交，或改用云端模型。")
        return llm.format.render(system.toString(), fill(turns.map { it.second.length }, keep, room - need).map { turns[it] })
    }

    private fun describeTools(tools: JsonArray): String {
        val sb = StringBuilder("可用工具（每行：名字(参数:类型，带*的必填) — 作用）：\n")
        for (el in tools) {
            val f = (el as? JsonObject)?.get("function") as? JsonObject ?: continue
            val name = (f["name"] as? JsonPrimitive)?.contentOrNull ?: continue
            if (name !in ALLOWED) continue
            val desc = ((f["description"] as? JsonPrimitive)?.contentOrNull ?: "").take(90)
            val params = f["parameters"] as? JsonObject
            val props = params?.get("properties") as? JsonObject
            val required = (params?.get("required") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet() ?: emptySet()
            val args = props?.entries?.joinToString("，") { (k, v) ->
                val type = ((v as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull ?: "string"
                k + (if (k in required) "*" else "") + ":" + type
            } ?: ""
            sb.append("- ").append(name).append('(').append(args).append(") — ").append(desc).append('\n')
        }
        sb.append("\n要用工具时，这一轮只输出一行：<tool_call>{\"name\":\"工具名\",\"arguments\":{参数}}</tool_call>，一次只调用一个，然后等结果。")
        sb.append("拿到足够信息、或任务完成后，直接用中文简短回答，不要再输出 tool_call。")
        return sb.toString()
    }

    companion object {
        private val CALL_RE = Regex("(?s)<tool_call>\\s*(\\{.*?\\})\\s*</tool_call>")
        private const val MAX_RESULT_CHARS = 1500
        private const val MAX_PROMPT_CHARS = 5200
        private const val MIN_ROOM = 300
        /** 必须带的之外，从最近的往前补，直到放不下。返回按原顺序排好的位置。 */
        internal fun fill(sizes: List<Int>, must: Set<Int>, spare: Int): List<Int> { val keep = java.util.TreeSet(must); var left = spare
            for (i in sizes.indices.reversed()) if (i !in keep) { if (sizes[i] > left) break; keep.add(i); left -= sizes[i] }
            return keep.toList() }

        /** The basic tools offered to the local model (names as the AI sees them: dots become underscores). */
        val ALLOWED = setOf(
            "device_list_apps", "device_open_app", "device_open_url", "device_get_info",
            "screen_read", "screen_tap", "screen_type_text", "screen_scroll", "screen_back", "screen_nav",
            "screen_wait", "user_ask", "timer_set", "alarm_set", "notes_write", "notes_read", "calc_eval", "flashlight_set", "media_control"
        )
    }
}
