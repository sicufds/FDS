package app.fds.webai

import app.fds.core.ai.AgentLoop
import app.fds.core.ai.ChatBackend
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.IOException

/**
 * Uses a web AI (the user's own subscription, shown in the FDS web container) as the brain.
 * Tools are described in text; the AI answers with a tool_call tag holding JSON. Parsing is tolerant
 * (tags, fenced json blocks, bare json). A bad format gets a short correction, a few times, then a clear error.
 * Only new messages are sent each step; if the page was lost, a fresh chat is opened and the whole task is resent.
 */
class WebBrainBackend(private val session: WebPage) : ChatBackend {
    private var sent = 0
    private var started = false
    @Volatile private var aborted = false

    init {
        session.cancelled = false
    }

    override fun abort() {
        aborted = true
        session.cancelled = true
    }

    override fun complete(messages: JsonArray, tools: JsonArray): JsonObject {
        if (aborted) throw IOException("已停止")
        val names = toolNames(tools)
        var fresh = !started
        var text = if (fresh) opening(messages, tools) else delta(messages)
        // 1.9.31：用户发了图，就随这一句一起放进网页（网页版 AI 自己能看）
        val imgs = pendingImages; pendingImages = emptyList()
        var reply = session.ask(text, fresh, images = imgs)
        if (!fresh && (reply.status == "ERROR" || reply.status == "TIMEOUT") && !reply.detail.contains("悬浮窗权限")) {
            fresh = true
            text = opening(messages, tools)
            reply = session.ask(text, true, images = imgs)
        }
        var tries = 0
        // 刚问过它「是不是照抄」的那段命令：原样再发一次就是确认要做
        var unsure: String? = null
        while (true) {
            if (aborted || session.cancelled) throw IOException("已停止")
            when (reply.status) {
                "NEED_LOGIN" -> throw IOException("网页版需要重新登录：请到“工具”页点击“打开网页（登录）”，登录后再让我继续。")
                "NEED_HUMAN" -> throw IOException("网页要求人工验证（验证码等）：请到“工具”页点击“打开网页（登录）”，完成验证后再让我继续。")
                "LIMIT" -> throw IOException("该网站额度已用尽或请求过于频繁：" + reply.detail + "。可以请稍后重试，或换一个网站/切回 API 模式。")
                "OK" -> {}
                else -> throw IOException("网页 AI 未响应：" + reply.detail.ifBlank { reply.status })
            }
            started = true
            // 1.9.103：一轮可以带好几个互不依赖的调用（网页版每来回一轮要十几秒，这是最大的提速）
            val whole = reply.raw ?: reply.text
            val asked = if (AgentLoop.COMMAND_ID in names) commandIn(whole, messages) else null
            if (asked?.problem != null && !(asked.quoted && asked.command == unsure) && tries < 2) {
                tries++; unsure = asked.command
                reply = session.ask(asked.problem, false)
                continue
            }
            val calls = when {
                asked == null -> parseAll(reply.text, names)
                // 问了几次还是说不清要不要执行：一条都不执行，原话给用户看
                asked.problem != null && !(asked.quoted && asked.command == unsure) -> emptyList()
                else -> listOf(AgentLoop.COMMAND_ID to JsonObject(mapOf("command" to JsonPrimitive(asked.command))))
            }
            if (calls.isNotEmpty() || asked != null || !looksLikeCall(reply.text) || tries >= 2) {
                sent = messages.size + 1
                return build(if (asked?.command != null && calls.isNotEmpty()) whole else reply.text, calls)
            }
            tries++
            reply = session.ask(
                "格式不对。不要用 DSML/invoke 那种格式。要调用工具请只输出一行普通文字：<tool_call>{\"name\":\"工具名\",\"arguments\":{完整参数}}</tool_call>，工具名必须在清单里，参数要写完整（不要写 placeholder）。如果不需要工具，直接用中文回答。",
                false
            )
        }
    }

    /** 回复里直接写的 fds 命令。和 <tool_call> 混着写时先后说不清，也退回去。 */
    private fun commandIn(text: String, messages: JsonArray): WebCommand.Found? {
        val ms = messages.mapNotNull { it as? JsonObject }
        val own = ms.flatMap { m -> (m["tool_calls"] as? JsonArray).orEmpty() }.mapNotNull { (it as? JsonObject)?.get("function") as? JsonObject }
            .filter { str(it, "name") == AgentLoop.COMMAND_ID }.map { commandOf(it) }
        val rest = text.replace(TAG, "")
        val found = WebCommand.find(rest, ms.filter { str(it, "role") == "tool" }.map { str(it, "content") }, own) ?: return null
        return if (rest != text) WebCommand.Found(null, "都未执行：一次回复里要么写 fds 命令，要么写 <tool_call>，不要两种一起写。先发要先做的。") else found
    }

    private fun commandOf(function: JsonObject): String = try {
        str(Json.parseToJsonElement(str(function, "arguments")).jsonObject, "command")
    } catch (e: Exception) { "" }

    private fun toolNames(tools: JsonArray): Set<String> = tools.mapNotNull {
        (((it as? JsonObject)?.get("function") as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull
    }.toSet()

    private fun str(m: JsonObject, k: String): String = (m[k] as? JsonPrimitive)?.contentOrNull ?: ""

    private fun opening(messages: JsonArray, tools: JsonArray): String {
        val sb = StringBuilder()
        val system = StringBuilder()
        val turns = ArrayList<String>()
        for (el in messages) {
            val m = el as? JsonObject ?: continue
            when (str(m, "role")) {
                "system" -> system.append(str(m, "content"))
                "user" -> turns.add("用户：" + str(m, "content"))
                "assistant" -> {
                    val c = str(m, "content")
                    // Stop/error notices are FDS's own messages, not the AI's words: never replay them into the web chat.
                    if (!isNotice(c) || callsText(m).isNotEmpty()) turns.add("你：" + c + callsText(m))
                }
                "tool" -> turns.add("<tool_response>\n" + str(m, "content").take(MAX_RESULT) + "\n</tool_response>")
            }
        }
        // 仅对话：只有一个隔离的 Python，不讲怎么操作手机
        if (toolNames(tools) == setOf(app.fds.ChatBox.NAME)) sb.append(BOX).append(system)
        else {
        val commands = AgentLoop.COMMAND_ID in toolNames(tools)
        sb.append("你现在是手机助手的大脑。下面是规则和工具，请严格遵守。\n\n").append(if (commands) INTRO + COMMANDS + app.fds.core.command.FdsCommand.help(verbs = app.fds.core.command.FdsCommand.VERBS.filter { it.noun != "wait" }) + OTHERS else INTRO + PROTOCOL).append("\n\n").append(system).append("\n\n").append(describe(tools))
        }
        sb.append("\n\n以下是目前的对话与进展（请接着往下做）：\n")
        val tail = turns.takeLast(12)
        if (tail.size < turns.size) sb.append("（更早的内容已省略）\n")
        for (t in tail) sb.append(t).append('\n')
        return sb.toString()
    }

    private fun delta(messages: JsonArray): String {
        val sb = StringBuilder()
        for (i in sent until messages.size) {
            val m = messages[i] as? JsonObject ?: continue
            when (str(m, "role")) {
                "tool" -> sb.append("<tool_response>\n").append(str(m, "content").take(MAX_RESULT)).append("\n</tool_response>\n")
                "user" -> sb.append(str(m, "content")).append('\n')
            }
        }
        return sb.toString().ifBlank { "请继续。" }
    }

    private fun callsText(m: JsonObject): String {
        val sb = StringBuilder()
        (m["tool_calls"] as? JsonArray)?.forEach { c ->
            val f = (c as? JsonObject)?.get("function") as? JsonObject ?: return@forEach
            val command = if (str(f, "name") == AgentLoop.COMMAND_ID) commandOf(f) else ""
            if (command.isNotEmpty()) { sb.append("\n```fds\n").append(command).append("\n```"); return@forEach }
            sb.append("\n<tool_call>{\"name\":\"").append(str(f, "name")).append("\",\"arguments\":")
                .append(str(f, "arguments").ifBlank { "{}" }).append("}</tool_call>")
        }
        return sb.toString()
    }

    private fun describe(tools: JsonArray): String {
        // 命令能做的，不再把旧工具也列一遍：同一件事两种写法，它会挑麻烦的那种。照旧工具名写来的仍然认
        val commands = AgentLoop.COMMAND_ID in toolNames(tools)
        val sb = StringBuilder(if (commands) "命令以外的工具（名字(参数:类型，带*必填) — 作用）：\n" else "可用工具（名字(参数:类型，带*必填) — 作用）：\n")
        for (el in tools) {
            val f = (el as? JsonObject)?.get("function") as? JsonObject ?: continue
            val name = str(f, "name")
            if (name.isEmpty() || commands && (name == AgentLoop.COMMAND_ID || name in COVERED)) continue
            val params = f["parameters"] as? JsonObject
            val props = params?.get("properties") as? JsonObject
            val req = (params?.get("required") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet() ?: emptySet()
            val args = props?.entries?.joinToString("，") { (k, v) ->
                k + (if (k in req) "*" else "") + ":" + (((v as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull ?: "string")
            } ?: ""
            sb.append("- ").append(name).append('(').append(args).append(") — ").append(str(f, "description").take(140)).append('\n')
        }
        sb.append("\n要用工具时，把调用写在一个 ``` 代码块里（这样代码的缩进不会丢），每个调用一行：<tool_call>{\"name\":\"工具名\",\"arguments\":{参数}}</tool_call>。")
        sb.append("互不依赖的几步（比如写几个文件、先读几个文件）可以在同一轮一起发，最多 5 个，我按顺序执行后把结果一起发回；要看上一步结果才能决定的，就等结果。")
        sb.append("处理数据、打包、批量改文件，尽量用一段 code.exec 把检查、处理、验证一次做完。代码块前面可以写一句进度说明给用户看。")
        sb.append("任务完成或不需要工具时，直接用中文简短回答，不要输出 tool_call。")
        return sb.toString()
    }

    // 1.9.30：网页版 DeepSeek 有时用它自己的 DSML 格式（<｜DSML｜invoke name=…>）调用工具，以前认不出来，原样当成回答给了用户
    private fun looksLikeCall(t: String): Boolean = t.contains("tool_call") || t.contains("DSML") || t.contains("invoke name=") ||
        (t.contains("\"name\"") && t.contains("\"arguments\""))

    private fun parse(t: String, names: Set<String>): Pair<String, JsonObject>? {
        parseDsml(t, names)?.let { return it }
        val cands = ArrayList<String>()
        TAG.findAll(t).forEach { cands.add(it.groupValues[1]) }
        FENCE.findAll(t).forEach { cands.add(it.groupValues[1]) }
        val a = t.indexOf('{')
        val b = t.lastIndexOf('}')
        if (a in 0 until b) cands.add(t.substring(a, b + 1))
        for (c in cands) {
            val obj = try {
                Json.parseToJsonElement(c.trim()).jsonObject
            } catch (e: Exception) {
                continue
            }
            val name = str(obj, "name").replace('.', '_')
            if (name !in names) continue
            val args = (obj["arguments"] as? JsonObject) ?: (obj["parameters"] as? JsonObject) ?: JsonObject(emptyMap())
            return name to args
        }
        return null
    }

    /** 一轮里所有的 <tool_call>（最多 5 个）；没有标签时退回原来的宽松解析（只取一个）。 */
    private fun parseAll(t: String, names: Set<String>): List<Pair<String, JsonObject>> {
        val tagged = parseTagged(t, names)
        if (tagged.isNotEmpty()) return tagged
        return listOfNotNull(parse(t, names))
    }

    private fun build(text: String, calls: List<Pair<String, JsonObject>>): JsonObject {
        val content = text.replace(TAG, "").let { if (calls.isEmpty()) it else it.replace(FENCE, "") }.replace(Regex("```[a-zA-Z]*\\s*```"), "").trim()
            .let { if (it.contains("DSML")) "（网页版 AI 的工具调用格式错误，未完成。请重新提交，或改用密钥模式。）" else it }
            // 1.9.113：有调用时只留前面那句给人看的话（网页把代码块渲染成「代码」+ 半截标签时，以前会把原始调用显示出来）
            .let { c -> if (calls.isEmpty()) c else Regex("<tool_call|```|(^|\\n)\\s*(代码|Code|code|json|JSON|Python|python|fds)\\s*(\\n|$)").find(c)?.let { m -> c.substring(0, m.range.first).trim() } ?: c }
        return buildJsonObject {
            put("role", "assistant")
            // 有调用时，前面那句进度说明也留着（给用户看）
            put("content", if (calls.isNotEmpty()) content.take(300) else content)
            if (calls.isNotEmpty()) {
                put("tool_calls", JsonArray(calls.map { call -> buildJsonObject {
                    put("id", "web_" + System.nanoTime())
                    put("type", "function")
                    put("function", buildJsonObject {
                        put("name", call.first)
                        put("arguments", call.second.toString())
                    })
                } }))
            }
        }
    }

    companion object {
        /** 1.9.118：网页版的调用协议放在最前面（以前压在一万多字规则后面，ChatGPT 会把工具当成普通文字，说自己用不了手机）。 */
        const val INTRO = "【先读这一段】\n" +
            "你在一部真实的安卓手机上干活。下方的命令和工具都由手机上的 FDS 客户端真实执行（打开应用、点屏幕、读写文件、跑代码都行）。" +
            "它们不是你自己平台的原生工具：你自己的工具列表里没有它们，不代表无法使用。不要说「我无法操作手机」，直接写。是否做成，以 FDS 发回的 <tool_response> 为准。\n"
        const val PROTOCOL = "【FDS 工具调用协议】\n" +
            "调用方法：在回复里输出一行 <tool_call>{\"name\":\"工具名\",\"arguments\":{参数}}</tool_call>，FDS 会执行并把真实结果发回给你。" +
            "工具名写成 screen.read 或 screen_read 都可以。\n" +
            "例子（用户要你打开计算器）：先输出 <tool_call>{\"name\":\"device_list_apps\",\"arguments\":{\"query\":\"计算器\"}}</tool_call>，" +
            "收到结果中的包名后再输出 <tool_call>{\"name\":\"device_open_app\",\"arguments\":{\"package\":\"包名\"}}</tool_call>。"
        /** 仅对话时的说明。 */
        const val BOX = "【先读这一段】\n你在手机中的 FDS 客户端上陪用户聊天。需要运行代码时，FDS 会真的替你运行：在回复最后写一个代码块，里面只有一行\n" +
            "```\n<tool_call>{\"name\":\"run_python\",\"arguments\":{\"code\":\"完整的 Python 代码\"}}</tool_call>\n```\n" +
            "code 是 JSON 字符串：换行写成 \\n，双引号写成 \\\"。这不是你自己平台的工具，你的工具列表里没有它，照样能用。" +
            "写完就停下，等 FDS 在 <tool_response> 里把真实结果发回来，不要自己编结果。存在当前文件夹中的图片、gif 和其他文件会直接显示给用户。不需要运行代码时，直接回答。\n\n"
        /** 1.9.295：命令写法。比 JSON 好写，网页也不会吞掉花括号。1.9.306 起手机上的事只教这一种。 */
        const val COMMANDS = "【怎么操作手机：写 fds 命令】手机存储中的文件、打开应用、看屏幕和点屏幕、撤回改动，都在回复最后写一个 fds 代码块：\n" +
            "```fds\nfds app open 计算器\nfds screen read\n```\n" +
            "一行一条，前一条失败后面就不执行。每次回复只写一个 fds 代码块，后面不要再写别的，也不要和 <tool_call> 一起用。" +
            "规则里提到 screen.read、device.open_app、fs.list 这类名字时，写对应的命令。\n"
        private const val OTHERS = "\n\n命令无法执行的（跑代码、工作区文件、定时、记忆这些），才用后面列出的工具：输出一行 <tool_call>{\"name\":\"工具名\",\"arguments\":{参数}}</tool_call>。"
        /** 命令完全能代替的工具。参数更多、命令写不出来的（等文字消失、工作区文件）不在里面。 */
        internal val COVERED = setOf("fs.list", "fs.search", "fs.hash", "fs.write", "fs.edit", "fs.mkdir", "fs.move", "fs.copy", "fs.delete", "fs.open", "system.look", "system.run", "remote.list", "remote.run", "device.open_app", "device.list_apps", "web.fetch", "undo",
            "screen.read", "screen.elements", "screen.tap", "screen.tap_point", "screen.long_press", "screen.type_text", "screen.scroll", "screen.swipe", "screen.back", "screen.nav", "screen.wait_text", "screen.read_image", "screen.capture")
            .map { it.replace('.', '_') }.toSet()
        /** 这次任务里用户发的图，等第一次问网页 AI 时一起发。 */
        @Volatile var pendingImages: List<java.io.File> = emptyList()

        private val DSML_INVOKE = Regex("(?s)invoke\\s+name=\"([A-Za-z0-9_.]+)\"\\s*>(.*?)(?:</[^>]*invoke\\s*>|$)")
        private val DSML_PARAM = Regex("(?s)parameter\\s+name=\"([A-Za-z0-9_]+)\"([^>]*)>(.*?)</[^>]*parameter\\s*>")

        /** 读 DeepSeek 网页版的 DSML 工具调用。参数是占位符（网页把长内容折叠了）就当没读到，让它用标准格式重发。 */
        internal fun parseDsml(t: String, names: Set<String>): Pair<String, JsonObject>? {
            if (!t.contains("invoke")) return null
            val inv = DSML_INVOKE.find(t) ?: return null
            val name = inv.groupValues[1].replace('.', '_')
            if (name !in names) return null
            val args = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>()
            for (m in DSML_PARAM.findAll(inv.groupValues[2])) {
                val raw = m.groupValues[3].trim()
                if (raw.isEmpty() || raw.equals("placeholder", true)) return null
                val isString = !m.groupValues[2].contains("string=\"false\"")
                args[m.groupValues[1]] = if (isString) JsonPrimitive(raw)
                    else try { Json.parseToJsonElement(raw) } catch (e: Exception) { JsonPrimitive(raw) }
            }
            return name to JsonObject(args)
        }

        private val TAG = Regex("(?s)<tool_call>\\s*(\\{.*?\\})\\s*</tool_call>")

        internal fun parseTagged(t: String, names: Set<String>): List<Pair<String, JsonObject>> =
            TAG.findAll(t).mapNotNull { m ->
                val obj = try { Json.parseToJsonElement(m.groupValues[1].trim()).jsonObject } catch (e: Exception) { return@mapNotNull null }
                val name = ((obj["name"] as? JsonPrimitive)?.contentOrNull ?: "").replace('.', '_')
                if (name !in names) return@mapNotNull null
                name to ((obj["arguments"] as? JsonObject) ?: (obj["parameters"] as? JsonObject) ?: JsonObject(emptyMap()))
            }.take(5).toList()
        private val FENCE = Regex("(?s)```(?:json)?\\s*(\\{.*?\\})\\s*```")
        internal fun parseCall(t: String, names: Set<String>): Pair<String, JsonObject>? {
            val cands = ArrayList<String>()
            TAG.findAll(t).forEach { cands.add(it.groupValues[1]) }
            FENCE.findAll(t).forEach { cands.add(it.groupValues[1]) }
            val a = t.indexOf('{')
            val b = t.lastIndexOf('}')
            if (a in 0 until b) cands.add(t.substring(a, b + 1))
            for (c in cands) {
                val obj = try { Json.parseToJsonElement(c.trim()).jsonObject } catch (e: Exception) { continue }
                val name = ((obj["name"] as? JsonPrimitive)?.contentOrNull ?: "").replace('.', '_')
                if (name !in names) continue
                val args = (obj["arguments"] as? JsonObject) ?: (obj["parameters"] as? JsonObject) ?: JsonObject(emptyMap())
                return name to args
            }
            return null
        }

        private const val MAX_RESULT = 3000
        private val NOTICES = listOf("已停止", "发生错误，已停止", "任务未执行。如需调整，请说明修改要求，将重新制定方案。")

        /** True for FDS's own stop/error replies (kept in history for the user, but meaningless to the AI). */
        internal fun isNotice(content: String): Boolean {
            val t = content.trim()
            return t.isEmpty() || NOTICES.any { t.startsWith(it) } || t.startsWith("连接 AI 失败") || t.startsWith("网页 AI 未响应")
        }
    }
}
