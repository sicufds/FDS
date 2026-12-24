package app.fds.core.runtime

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * 运行时 v3：模型交来的一份完整方案。
 * 模型只负责「想」：写出要做什么；怎么做、能不能做、做成没有，都由 FDS 决定。
 */
data class Envelope(
    val kind: String,            // script / plan / answer
    val code: String = "",
    val steps: JsonArray = JsonArray(emptyList()),
    val outputs: List<String> = emptyList(),
    val tools: List<String> = emptyList(),
    val answer: String = "",
    val summary: String = ""
)

object Envelopes {
    const val NAME = "submit_plan"
    const val MAX_STEPS = 40
    const val MAX_CODE = 60_000

    /** 提交方案的唯一工具（API 当原生工具用，网页版由文字协议转成同一个调用）。 */
    fun tool(): JsonObject = buildJsonObject {
        put("type", "function")
        putJsonObject("function") {
            put("name", NAME)
            put("description", "交一份完整方案，FDS 在手机上一次执行并自己验收。kind=program：用 phone 库改手机存储里文件的 Python（先预演、用户批准再执行）；kind=script：一段完整 Python（工作区里运行）；kind=plan：操作手机的步骤；kind=answer：不用动手，直接回答。")
            putJsonObject("parameters") {
                put("type", "object")
                putJsonObject("properties") {
                    putJsonObject("kind") { put("type", "string"); put("enum", buildJsonArray { add("program"); add("script"); add("plan"); add("answer") }) }
                    putJsonObject("summary") { put("type", "string"); put("description", "一句话说清要做什么（给用户看）") }
                    putJsonObject("code") { put("type", "string") }
                    putJsonObject("steps") { put("type", "array"); putJsonObject("items") { put("type", "object") } }
                    putJsonObject("outputs") { put("type", "array"); putJsonObject("items") { put("type", "string") }; put("description", "会生成的文件（工作区相对路径），FDS 会逐个检查") }
                    putJsonObject("tools") { put("type", "array"); putJsonObject("items") { put("type", "string") }; put("description", "脚本里要调用的 FDS 工具 id（没有就不写）") }
                    putJsonObject("answer") { put("type", "string"); put("description", "做完后告诉用户的话") }
                }
                put("required", buildJsonArray { add("kind") })
            }
        }
    }

    private fun str(o: JsonObject, k: String): String = (o[k] as? JsonPrimitive)?.contentOrNull ?: ""
    private fun list(o: JsonObject, k: String): List<String> = when (val v = o[k]) {
        is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
        is JsonPrimitive -> v.contentOrNull?.split(',', '\n')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        else -> emptyList()
    }

    fun parse(args: JsonObject): Envelope? {
        var kind = str(args, "kind").trim().lowercase()
        val steps = args["steps"] as? JsonArray ?: JsonArray(emptyList())
        val code = str(args, "code")
        if (kind.isEmpty()) kind = when { code.isNotBlank() -> "script"; steps.isNotEmpty() -> "plan"; str(args, "answer").isNotBlank() -> "answer"; else -> "" }
        if (kind.isEmpty()) return null
        return Envelope(kind, code, steps, list(args, "outputs"), list(args, "tools"), str(args, "answer"), str(args, "summary"))
    }

    /** 从模型的回复里找方案：优先工具调用，其次文字里的 <fds_plan>{…}</fds_plan>。返回方案和调用编号（文字协议没有编号）。 */
    fun fromMessage(msg: JsonObject): Pair<Envelope, String?>? {
        (msg["tool_calls"] as? JsonArray)?.forEach { c ->
            val o = c as? JsonObject ?: return@forEach
            val f = o["function"] as? JsonObject ?: return@forEach
            if (str(f, "name") != NAME) return@forEach
            val a = f["arguments"]
            val args: JsonObject? = when (a) {
                is JsonObject -> a
                is JsonPrimitive -> try { Json.parseToJsonElement(a.contentOrNull ?: "") as? JsonObject } catch (e: Exception) { null }
                else -> null
            }
            if (args != null) parse(args)?.let { return it to (o["id"] as? JsonPrimitive)?.contentOrNull }
        }
        return fromText(str(msg, "content"))?.let { it to null }
    }

    fun fromText(text: String): Envelope? {
        val m = Regex("<fds_plan>([\\s\\S]*?)</fds_plan>").find(text) ?: return null
        val body = m.groupValues[1].trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
        return try { (Json.parseToJsonElement(body) as? JsonObject)?.let { parse(it) } } catch (e: Exception) { null }
    }

    private val KNOWN_OPS = setOf("open", "tap", "type", "keys", "scroll", "back", "wait", "expect", "assert", "read", "set", "if_seen", "loop", "call")

    /**
     * 执行前的静态检查：不合格的方案不执行，直接打回让模型改。返回问题列表（空 = 合格）。
     * [known] = 这次能用的工具 id。
     */
    fun lint(e: Envelope, known: Set<String>): List<String> {
        val p = ArrayList<String>()
        when (e.kind) {
            "script", "program" -> {
                if (e.code.isBlank()) p.add("kind=" + e.kind + " 但没有 code")
                if (e.kind == "program" && !Regex("(from|import)\\s+phone").containsMatchIn(e.code)) p.add("kind=program 的代码要用 from phone import files")
                if (e.code.length > MAX_CODE) p.add("code 太长（超过 $MAX_CODE 字），拆小或精简")
            }
            "plan" -> {
                if (e.steps.isEmpty()) p.add("kind=plan 但没有 steps")
                if (e.steps.size > MAX_STEPS) p.add("steps 太多（超过 $MAX_STEPS 步）")
                lintSteps(e.steps, known, p, 0)
            }
            "answer" -> if (e.answer.isBlank()) p.add("kind=answer 但没有 answer")
            else -> p.add("kind 只能是 program、script、plan 或 answer")
        }
        for (t in e.tools) if (t !in known) p.add("tools 里的 $t 不存在或这次不能用")
        for (o in e.outputs) if (!safeRel(o)) p.add("outputs 里的 $o 必须是工作区里的相对路径")
        return p
    }

    private fun lintSteps(steps: JsonArray, known: Set<String>, p: MutableList<String>, depth: Int) {
        if (depth > 3) { p.add("步骤嵌套太深"); return }
        for ((i, s) in steps.withIndex()) {
            val o = s as? JsonObject
            if (o == null) { p.add("第 ${i + 1} 步不是对象"); continue }
            val op = str(o, "do")
            if (op !in KNOWN_OPS) p.add("第 ${i + 1} 步的 do=" + op.ifEmpty { "（空）" } + " 不认识，只能用 " + KNOWN_OPS.joinToString("/"))
            if (op == "call") {
                val t = str(o, "tool")
                if (t == "plan.run") p.add("第 ${i + 1} 步不能在计划里再套计划")
                else if (t !in known) p.add("第 ${i + 1} 步调用的工具 " + t.ifEmpty { "（空）" } + " 不存在或这次不能用")
            }
            for (k in listOf("steps", "then", "else")) (o[k] as? JsonArray)?.let { lintSteps(it, known, p, depth + 1) }
        }
    }

    fun safeRel(path: String): Boolean {
        val t = path.trim()
        if (t.isEmpty() || t.startsWith("/") || t.contains("\\") || t.contains(":")) return false
        return t.split('/').none { it == ".." }
    }

    /** 方案指纹：用户看到并同意的，就是这一份。 */
    fun fingerprint(e: Envelope): String {
        val canon = e.kind + "\u0000" + e.code + "\u0000" + e.steps.toString() + "\u0000" + e.outputs.joinToString("\u0001") + "\u0000" + e.tools.sorted().joinToString("\u0001")
        val md = java.security.MessageDigest.getInstance("SHA-256").digest(canon.toByteArray())
        return md.joinToString("") { "%02x".format(it) }.take(16)
    }

    /** 计划里用到的工具（给契约和步骤卡用）。 */
    fun stepTools(steps: JsonArray): Set<String> {
        val out = HashSet<String>()
        fun walk(a: JsonArray) {
            for (s in a) {
                val o = s as? JsonObject ?: continue
                when (str(o, "do")) {
                    "open" -> { out.add("device.open_app"); out.add("device.list_apps") }
                    "tap" -> out.add("screen.tap")
                    "keys" -> { out.add("screen.tap_keys"); out.add("screen.tap") }
                    "type" -> out.add("screen.type_text")
                    "scroll" -> out.add("screen.scroll")
                    "back" -> out.add("screen.back")
                    "read", "expect", "assert", "if_seen" -> { out.add("screen.read"); out.add("screen.read_image"); out.add("screen.wait_for") }
                    "wait" -> out.add("screen.wait_for")
                    "call" -> str(o, "tool").takeIf { it.isNotEmpty() }?.let { out.add(it) }
                }
                for (k in listOf("steps", "then", "else")) (o[k] as? JsonArray)?.let { walk(it) }
            }
        }
        walk(steps)
        return out
    }

    @Suppress("unused")
    private fun dummy(e: JsonElement) = e
}
