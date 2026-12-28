package app.fds.plugin

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 跑一次插件：把代码交给隔离的 JavaScript 环境，它每要做一件事就停下来等，由这里去做，再把结果送回去。
 * 隔离环境里没有文件、网络和安卓接口，能做的只有 [Host] 这几样。送出来的内容一律当作不可信。
 */
class PluginSession(private val engine: Engine, private val boot: String, private val host: Host) {
    interface Engine {
        /** 执行一段代码，返回字符串结果；返回 Promise 时等它完成。写错了抛 [ScriptError]。 */
        fun eval(code: String): String
        /** 把一大块数据送进去，代码里按名字取，只能取一次。 */
        fun give(name: String, data: ByteArray) { throw IllegalStateException("送不进去") }
        fun close()
    }
    class ScriptError(message: String) : Exception(message)
    interface Host {
        val stopped: Boolean
        fun command(text: String): Pair<Boolean, String>
        fun ask(question: String, options: List<String>): Pair<Boolean, String>
        fun sleep(seconds: Double)
        fun print(text: String)
        /** 看屏幕和处理图片。 */
        fun live(ask: JsonObject, queued: Long = System.nanoTime()): Pair<Boolean, String> = false to "这里不能看屏幕"
        /** 用户的手有动静时，用 tell 告诉插件。 */
        fun hands(tell: (String) -> Unit) {}
        /** 直接用一个工具。list：只查有哪些。 */
        fun tool(ask: JsonArray, list: Boolean): Pair<Boolean, String> = false to "这里不能用工具"
        /** 插件自己存的东西：[做什么, 名字, 值]。 */
        fun store(ask: JsonArray): Pair<Boolean, String> = false to "这里不能存东西"
        /** 浮窗里的界面。用户动了哪一样，就用 tell 告诉它；可以来自别的线程。 */
        fun panel(ask: JsonObject, tell: (String, JsonPrimitive) -> Unit): Pair<Boolean, String> = false to "这里不能显示界面"
    }
    /** line：代码里出错的那一行，从 1 数起；0 = 说不准。value：工具交回来的结果，一段 JSON；没有用工具就是空。 */
    data class Outcome(val ok: Boolean, val message: String = "", val line: Int = 0, val value: String? = null)
    /** 只用它里面的一个工具：工具名和已经核对过的参数。 */
    data class Call(val tool: String, val args: JsonObject)

    /** 正在算和等着算的批量看图。 */
    private val looking = java.util.concurrent.atomic.AtomicInteger()
    /** 有界面开着。 */
    private var lively = false
    private val clock = lazy { java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "fds-plugin-clock").apply { isDaemon = true } } }

    /** 这几件事要花时间，放在单独的线程上：等的时候，插件还能马上叫停、微调、松开。同一条线上的仍然一件一件做。 */
    private val lanes = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.ExecutorService>()
    private fun lane(name: String) = lanes.getOrPut(name) { java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "fds-plugin-$name").apply { isDaemon = true } } }

    fun run(code: String, call: Call? = null): Outcome {
        try {
            host.hands { json -> try { clock.value.execute { try { engine.eval("__hand($json)") } catch (_: Exception) { } } } catch (_: java.util.concurrent.RejectedExecutionException) { } }
            engine.eval(boot)
            // 第一行前面加的字不换行，行号和用户看到的一致
            try { engine.eval(wrap(code)) } catch (e: ScriptError) { return PluginErrors.syntax(e.message.orEmpty(), code) }
            engine.eval(if (call == null) "__go(__main)" else "__call(__main,${JsonPrimitive(call.tool)},${call.args})")
            while (true) {
                if (host.stopped) return STOPPED
                val batch = Json.parseToJsonElement(engine.eval("__next()")) as JsonArray
                for (m in batch) {
                    if (host.stopped) return STOPPED
                    val o = m as JsonObject; val text = (o["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    when ((o["kind"] as? JsonPrimitive)?.contentOrNull) {
                        "print" -> host.print(text.take(MAX_PRINT))
                        "done" -> return Outcome(true, value = if (call == null) null else text.ifEmpty { "null" })
                        "fail" -> return PluginErrors.runtime(text, (o["stack"] as? JsonPrimitive)?.contentOrNull.orEmpty(), code)
                        "fds" -> reply(o, host.command(text))
                        "input" -> reply(o, (Json.parseToJsonElement(text) as JsonArray).let { a ->
                            host.ask((a[0] as JsonPrimitive).content.take(200), (a[1] as JsonArray).map { (it as JsonPrimitive).content.take(40) }.take(4)) })
                        "live" -> { val a = Json.parseToJsonElement(text) as JsonObject; val op = (a["op"] as? JsonPrimitive)?.contentOrNull
                            if (op == "hold" || op == "observe") lively = true
                            val slow = when (op) { "next" -> "eyes"; "mark", "filePick" -> "person"; "visionMotion" -> "motion"; "go", "stay" -> "fingers${((a["hand"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0) % 10}"; else -> if (op?.startsWith("visionTrack") == true) "tracks" else if (op?.startsWith("visionSet") == true) "photos" else if (op?.startsWith("file") == true) "files" else null }
                            if (op == "visionBatchRun" || op == "visionDetect") {
                                // 最多一个在算、一个在等。再多就当场说忙，不越排越长
                                val at = System.nanoTime()
                                if (looking.incrementAndGet() > 2) { looking.decrementAndGet(); reply(o, false to "VISION/BUSY 上一批还没算完。等它回来再发下一批") }
                                else lane("vision").execute { val r = try { host.live(a, at) } catch (e: Throwable) { false to "VISION/INTERNAL " + e.javaClass.simpleName } finally { looking.decrementAndGet() }; try { reply(o, r) } catch (_: Exception) { } }
                            } else if (slow == null) reply(o, host.live(a)) else lane(slow).execute { try { reply(o, try { host.live(a) } catch (e: Exception) { false to "运行环境出错：" + (e.message ?: e.javaClass.simpleName).take(200) }) } catch (_: Exception) { } } }
                        "tool" -> reply(o, host.tool(Json.parseToJsonElement(text) as JsonArray, false))
                        "tools" -> reply(o, host.tool(JsonArray(listOf(JsonPrimitive(text))), true))
                        "store" -> reply(o, host.store(Json.parseToJsonElement(text) as JsonArray))
                        "panel" -> { val a = Json.parseToJsonElement(text) as JsonObject; val op = (a["op"] as? JsonPrimitive)?.contentOrNull
                            // 从界面线程来的：脚本正忙时送不进去，不能让界面等它
                            val r = host.panel(a) { id, v -> try { clock.value.execute { try { engine.eval("__event(${JsonPrimitive(id)},$v)") } catch (_: Exception) { } } } catch (_: java.util.concurrent.RejectedExecutionException) { } }
                            if (r.first && op == "open") lively = true; reply(o, r) }
                        // 有界面时，等待不能占住这条线程，不然用户点了按钮要等它睡醒才有反应
                        "sleep" -> { val s = (text.toDoubleOrNull() ?: 0.0).coerceIn(0.0, 3600.0)
                            if (lively) clock.value.schedule({ try { reply(o, true to "") } catch (_: Exception) { } }, (s * 1000).toLong(), java.util.concurrent.TimeUnit.MILLISECONDS) else { host.sleep(s); reply(o, true to "") } }
                        else -> return Outcome(false, "插件发来了不认识的请求。")
                    }
                }
            }
        } catch (e: ScriptError) {
            return if (host.stopped) STOPPED else Outcome(false, PluginErrors.explain(e.message.orEmpty()))
        } catch (e: Exception) {
            return if (host.stopped) STOPPED else Outcome(false, "运行环境出错：" + (e.message ?: e.javaClass.simpleName).take(200))
        } finally { if (clock.isInitialized()) clock.value.shutdownNow(); lanes.values.forEach { it.shutdownNow() }; try { engine.close() } catch (_: Exception) { } }
    }

    private fun reply(o: JsonObject, r: Pair<Boolean, String>) {
        val id = (o["id"] as? JsonPrimitive)?.intOrNull ?: return
        engine.eval("__reply($id,${r.first},${JsonPrimitive(r.second.take(MAX_REPLY))})")
    }

    companion object {
        private fun wrap(code: String) = "globalThis.__main=async()=>{$code\n};''\n//# sourceURL=main.js"

        /** 只看插件声明了哪些工具：代码会从头走一遍，但它要做的每件事都不送出来，什么也不会发生。用完关掉环境。 */
        internal fun menu(engine: Engine, boot: String, code: String): PluginTools.Menu = try {
            engine.eval(boot)
            try { engine.eval(wrap(code)); PluginTools.parse(engine.eval("__menu(__main)"), code) } catch (e: ScriptError) { PluginTools.Menu(emptyList(), PluginErrors.syntax(e.message.orEmpty(), code).let { (if (it.line > 0) "第 ${it.line} 行：" else "") + it.message }) }
        } catch (e: Exception) { PluginTools.Menu(emptyList(), PluginErrors.explain(e.message.orEmpty())) } finally { try { engine.close() } catch (_: Exception) { } }

        val STOPPED = Outcome(false, "已停止")
        private const val MAX_PRINT = 20_000
        private const val MAX_REPLY = 300_000
    }
}

/** 把 JavaScript 的报错写成新手看得懂的话，并指出是哪一行。 */
object PluginErrors {
    private val HERE = Regex("main\\.js:(\\d+)")
    /** 中文输入法打出来的符号，看着一样，代码不认。 */
    private val WIDE = mapOf('（' to "(", '）' to ")", '“' to "\"", '”' to "\"", '‘' to "'", '’' to "'", '；' to ";", '，' to ",", '：' to ":", '｛' to "{", '｝' to "}", '【' to "[", '】' to "]", '＝' to "=", '！' to "!", '＋' to "+", '。' to ".", '、' to ",")

    fun syntax(raw: String, code: String): PluginSession.Outcome {
        val lines = code.split('\n')
        // 报错里会带着出错那一行的原文，按它找行号；带了行号就直接用
        val shown = raw.lines().map { it.trim() }
        val line = HERE.find(raw)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..lines.size }
            ?: lines.indexOfFirst { l -> l.isNotBlank() && shown.any { it == l.trim() || it == "globalThis.__main=async()=>{" + l.trim() } }.plus(1).takeIf { it > 0 }
            ?: lines.indexOfFirst { wide(it) != null }.plus(1)
        val ended = "end of input" in raw
        val at = if (ended) lines.size else line
        val mark = lines.getOrNull(at - 1)?.let(::wide)
        return PluginSession.Outcome(false, if (mark != null && !ended) "有中文符号「$mark」，代码里要换成英文的 ${WIDE[mark]}" else explain(raw), at)
    }

    fun runtime(message: String, stack: String, code: String): PluginSession.Outcome {
        val line = HERE.find(stack)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..code.count { c -> c == '\n' } + 1 } ?: 0
        return PluginSession.Outcome(false, explain(message), line)
    }

    /** 引号里的中文符号是正常文字，不算。 */
    internal fun wide(line: String): Char? {
        var quote: Char? = null; var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                quote != null -> if (c == '\\') i++ else if (c == quote) quote = null
                c == '"' || c == '\'' || c == '`' -> quote = c
                c == '/' && line.getOrNull(i + 1) == '/' -> return null
                c in WIDE -> return c
            }
            i++
        }
        return null
    }

    /** 代码里的中文符号全部换成英文的，引号里的正常文字不动。 */
    fun fixWide(code: String): String {
        val out = StringBuilder(); var quote: Char? = null; var i = 0
        while (i < code.length) {
            val c = code[i]
            when {
                quote != null -> when {
                    c == '\\' && i + 1 < code.length -> { out.append(c).append(code[i + 1]); i++ }
                    // 中文引号开头的，遇到中文引号就算结束
                    (quote == '”' && c in "“”") || (quote == '’' && c in "‘’") -> { out.append(if (quote == '”') '"' else '\''); quote = null }
                    // 混着写的：中文引号开头、英文引号结尾
                    (quote == '”' && c == '"') || (quote == '’' && c == '\'') || c == quote -> { out.append(c); quote = null }
                    else -> out.append(c)
                }
                c == '/' && code.getOrNull(i + 1) == '/' -> { val end = code.indexOf('\n', i).let { if (it < 0) code.length else it }; out.append(code, i, end); i = end - 1 }
                c == '"' || c == '\'' || c == '`' -> { quote = c; out.append(c) }
                c == '“' || c == '”' -> { quote = '”'; out.append('"') }
                c == '‘' || c == '’' -> { quote = '’'; out.append('\'') }
                else -> out.append(WIDE[c] ?: c)
            }
            i++
        }
        return out.toString()
    }

    private val KNOWN = listOf(
        Regex("(\\S+) is not defined") to { m: MatchResult -> "没有叫 ${m.groupValues[1]} 的东西。检查有没有拼错，文字要加引号" },
        Regex("(\\S+) is not a function") to { m: MatchResult -> "${m.groupValues[1]} 不能当命令用。检查名字有没有拼错，前面是不是少了 await" },
        Regex("Cannot read propert(?:y|ies) of (null|undefined)(?: \\(reading '([^']*)'\\))?") to { m: MatchResult -> "前面的结果是空的，取不到「${m.groupValues[2]}」" },
        Regex("Assignment to constant variable") to { _: MatchResult -> "用 const 定下的名字不能再改，要改的用 let" },
        Regex("Identifier '([^']+)' has already been declared") to { m: MatchResult -> "${m.groupValues[1]} 已经用过这个名字了，第二次不要再写 let 或 const" },
        Regex("missing \\) after argument list") to { _: MatchResult -> "少了右括号 )，或者文字没有加引号" },
        Regex("Unexpected end of input") to { _: MatchResult -> "代码没写完，后面少了 } 或 )" },
        Regex("await is only valid") to { _: MatchResult -> "await 写在了普通函数里。在 function 前面加上 async" },
        Regex("Unexpected (?:identifier|string|number|token)(.*)") to { m: MatchResult -> "这里的写法不对" + m.groupValues[1].trim().trim('\'').let { if (it.isEmpty() || it.length > 40) "" else "，看看「$it」附近" } + "。常见原因是少了引号、逗号或括号" },
        Regex("Invalid or unexpected token") to { _: MatchResult -> "有不认识的符号，或者引号没有成对" },
        Regex("(?i)heap|memory") to { _: MatchResult -> "用的内存太多，已经停下。检查有没有停不下来的循环" }
    )

    /** 认得的给中文说明，原文留在后面，方便上网搜或拿去问 AI。 */
    fun explain(raw: String): String {
        val first = raw.lines().firstOrNull { it.isNotBlank() }?.trim()?.removePrefix("Uncaught ")?.take(300).orEmpty()
        val hit = KNOWN.firstNotNullOfOrNull { (re, say) -> re.find(raw)?.let(say) } ?: return first.ifEmpty { "插件出错了，没有说明原因" }
        return "$hit\n（原文：$first）"
    }
}
