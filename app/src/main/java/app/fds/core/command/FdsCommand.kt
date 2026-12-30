package app.fds.core.command

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * FDS 命令层：`fds 对象 动作 参数`。方案见 docs/COMMAND-LAYER.md。
 *
 * 只做翻译：命令变成现有工具的 id 和参数，经 [Port] 交给原来的入口，权限、弹窗、撤回记录都在那里，这里不判断也不绕过。
 * 每条命令必须完整对上一种写法；多余的参数、不认识的选项一律报错，不猜。
 */
class FdsCommand(private val port: Port, private val budgetMs: Long = BUDGET_MS, private val clock: () -> Long = System::currentTimeMillis) {
    /** 执行一个工具，返回（成功没，结果或原因）。 */
    fun interface Port { fun call(tool: String, args: JsonObject): Pair<Boolean, String> }

    /** 应用名 → 可能的（显示名，包名）。 */
    var apps: (String) -> List<Pair<String, String>> = { emptyList() }

    /** 只看不问：需要弹窗的一律返回失败。出错后想多给点提示时用，不能为了提示再去打扰用户。 */
    var peek: Port = port

    /** 只读入口：对方客户端把它当成不会改动手机的工具，可能不问用户就执行，所以会改动的命令一条都不能进来。 */
    var readOnly = false

    /** 手机里的智能体在用：弹窗会一直等到用户回应，没有「稍后再问结果」这回事；图片走文字识别，不走给外部 AI 传图的工具。 */
    var local = false
    /** 脚本在用：内容是程序拼好的，原样写，不猜它是不是把换行写错了。 */
    var exact = false
    private val verbs get() = VERBS.filter { it.noun != if (local) "wait" else "on" }

    private class Stop(message: String) : Exception(message)

    /** 返回（全部成功没，给 AI 看的文字）。 */
    fun run(command: String): Pair<Boolean, String> {
        val lines = try { CommandLine.split(command) } catch (e: CommandError) { return false to "写法不对：" + e.message }
        if (lines.isEmpty()) return true to help(verbs = verbs)
        // 先把每条都解析一遍：后面有写错的，前面的也不执行，免得做到一半
        val jobs = try { lines.map(::parse) } catch (e: CommandError) { return false to "没有执行。" + e.message }
        start = clock(); said.clear(); val out = StringBuilder()
        for ((i, j) in jobs.withIndex()) {
            fun rest() = if (i + 1 < jobs.size) "\n后面 ${jobs.size - i - 1} 条没有执行。" else ""
            if (i > 0 && late()) return false to out.append("时间到了，还有 ${jobs.size - i} 条没有执行，请从「${j.text}」接着发。").toString()
            if (jobs.size > 1) out.append("$ ").append(j.text).append('\n')
            try { out.append(j.act()).append('\n') }
            catch (e: Stop) { return false to out.append(e.message).append(rest()).toString() }
            catch (e: CommandError) { return false to out.append(e.message).append(rest()).toString() }
        }
        return true to out.toString().trimEnd()
    }

    /** 只看写法，不执行。有一条写错就返回原因，都对返回空。 */
    fun problem(command: String): String? = try { CommandLine.split(command).forEach(::parse); null } catch (e: CommandError) { e.message ?: "写法不对" }

    /** 里面会改动手机的那几条（不含多行内容）。只看写法，不执行；有写错的就一条都不会执行，返回空。 */
    fun changing(command: String): List<String> {
        val lines = try { CommandLine.split(command).onEach(::parse) } catch (_: CommandError) { return emptyList() }
        val was = readOnly; readOnly = true
        return try { lines.filter { l -> try { parse(l); false } catch (_: CommandError) { true } }.map { l -> l.words.joinToString(" ") { it.text }.removePrefix("$ ") } } finally { readOnly = was }
    }

    // 一条命令里可能有很多步，每步都可能等用户点允许；中转站一次最多等 110 秒，超过就拿不到结果
    private var start = 0L
    private fun late() = clock() - start > budgetMs
    /** 这次已经写过的说明。连着点十个键，同一段话只写一遍。 */
    private val said = HashSet<String>()

    private class Job(val text: String, val act: () -> String)
    private class Args(val verb: Verb, val list: List<CommandLine.Word>, val opts: Map<String, String>, val body: String?) {
        fun text(i: Int) = list[i].text
    }

    private fun parse(line: CommandLine.Line): Job {
        var w = line.words
        if (w.first().text == "$" ) w = w.drop(1)
        if (w.firstOrNull()?.text.equals("fds", true)) w = w.drop(1)
        w = shell(w)
        val shown = w.joinToString(" ") { it.text }.take(80)
        val noun = w.firstOrNull()?.text?.lowercase() ?: return Job("fds") { help(verbs = verbs) }
        if (noun in HELP) return Job("fds help") { help(w.drop(1).map { it.text }, verbs) }
        val kinds = verbs.map { it.noun }.distinct()
        val n = kinds.firstOrNull { it == noun } ?: NOUNS[noun] ?: throw CommandError("没有「fds $noun」。" + suggest(noun, verbs))
        // undo 没有第二个词
        if (n == "file" && w.getOrNull(1)?.text?.lowercase() in setOf("undo", "restore")) return parse(CommandLine.Line(w.drop(1).let { listOf(CommandLine.Word("undo", false)) + it.drop(1) }, line.body))
        val own = verbs.filter { it.noun == n }
        val second = w.getOrNull(1)?.text?.lowercase()
        val verb: Verb; val tail: List<CommandLine.Word>
        if (own.single0()) { verb = own[0]; tail = w.drop(1) } else {
            if (second == null || second in HELP) return Job("fds $n --help") { help(listOf(n), verbs) }
            verb = own.firstOrNull { it.name == second || second in it.alias } ?: throw CommandError("fds $n 没有「$second」。可以用：" + own.joinToString("、") { it.name } + "。" + close(second, own.map { it.name }))
            tail = w.drop(2)
        }
        if (n == "on" && tail.isNotEmpty() && (tail.size > 1 || tail[0].text !in HELP)) {
            // 后面整段原样交给另一台手机，由它解析
            if (tail.size < 2) throw CommandError("要写设备和命令。" + verb.usage())
            if (readOnly) throw CommandError("fds on 会改动手机，这个工具只能看。请改用 fds 工具执行同一条命令。")
            val rest = tail.drop(1); val text = if (rest.size == 1 && rest[0].quoted) rest[0].text else rest.joinToString(" ") { if (it.quoted || it.text.any { c -> c.isWhitespace() || c in "\"'&|;<>\\$`" }) "'" + it.text.replace("'", "'\\''") + "'" else it.text }
            val command = text + (line.body?.let { b -> var end = "EOF"; while (b.lines().any { it == end }) end += "_"; " <<'$end'\n$b$end" } ?: "")
            return Job("fds on ${tail[0].text} ${text.take(60)}") {
                val r = call("remote.run", o("device" to tail[0].text, "command" to command))
                // 没做完、不确定的不算成功，后面用 && 接着的命令不能继续
                if (r.str("state") in setOf("", "SUCCEEDED")) plain(r) else throw Stop(r.str("text").ifEmpty { r.str("note") })
            }
        }
        if (n == "on" && tail.isEmpty()) return Job("fds on") { plain(call("remote.list", o())) }
        if (n == "sys" && tail.isEmpty()) return Job("fds sys") { verb.full() }
        if (n == "sys" && (tail.size > 1 || tail[0].text !in HELP)) {
            // 后面整段都是系统命令，里面的 --user 这些不是 fds 的选项
            if (line.body != null) throw CommandError("fds sys 不接受 << 多行内容。")
            val op = try { SystemCommand.parse(tail.joinToString(" ") { it.text }) } catch (e: SystemCommand.No) { throw CommandError(e.message!!) }
            if (readOnly && !op.reads) throw CommandError("fds sys ${op.text} 会改动手机，这个工具只能看。请改用 fds 工具执行同一条命令。")
            return Job("fds sys ${op.text}") { plain(call(if (op.reads) "system.look" else "system.run", o("command" to op.text))) }
        }
        if (tail.any { !it.quoted && it.text in HELP }) return Job("fds $n ${verb.name} --help") { verb.full() }
        val list = ArrayList<CommandLine.Word>(); val opts = LinkedHashMap<String, String>(); var i = 0
        while (i < tail.size) {
            val t = tail[i]
            if (!t.quoted && t.text.startsWith("--") && t.text.length > 2) {
                val key = t.text.drop(2).substringBefore('=')
                if (key !in verb.options && key !in verb.flags) throw CommandError("fds $n ${verb.name} 没有选项 --$key。" + verb.usage())
                if (key in opts) throw CommandError("--$key 写了两次。")
                if (key in verb.flags) { if ('=' in t.text) throw CommandError("--$key 后面不用写值。" + verb.usage()); opts[key] = "true"; i++; continue }
                opts[key] = if ('=' in t.text) t.text.substringAfter('=') else tail.getOrNull(++i)?.text ?: throw CommandError("--$key 后面缺一个值。" + verb.usage())
            } else if (!t.quoted && Regex("-[A-Za-z]+").matches(t.text)) {
                // ls -la、rm -rf、mkdir -p 这类习惯写法：没有对应的行为，直接忽略会误导，只放过确实无害的
                if (t.text.drop(1).any { it !in verb.harmless }) throw CommandError("不支持选项 ${t.text}。" + verb.usage())
            } else list.add(t)
            i++
        }
        // 最后一项就是要写的话：中间有空格、忘了加引号，也当成一句
        if (verb.tail && line.body == null && list.size > verb.max) { val last = list.drop(verb.max - 1).joinToString(" ") { it.text }; while (list.size >= verb.max) list.removeAt(list.size - 1); list.add(CommandLine.Word(last, true)) }
        val a = Args(verb, list, opts, line.body)
        if (line.body != null && !verb.body) throw CommandError("fds $n ${verb.name} 不接受 << 多行内容。" + verb.usage())
        val count = list.size + if (line.body != null) 1 else 0
        if (count < verb.min) throw CommandError("缺少参数。" + verb.usage())
        if (count > verb.max) throw CommandError("多了参数「${list.last().text}」。路径或文字里有空格时要加引号。" + verb.usage())
        if (readOnly && !verb.reads && !(n == "undo" && list.isEmpty())) throw CommandError("fds $n ${verb.name}".trim() + " 会改动手机，这个工具只能看。请改用 fds 工具执行同一条命令。")
        val act = build(a)
        return Job("fds $shown", act)
    }
    private fun List<Verb>.single0() = size == 1 && this[0].name.isEmpty()

    // ---- 执行 ----

    private fun call(tool: String, args: JsonObject, by: Port = port): JsonObject {
        val (id, a) = try { app.fds.tools.files.AppDataPath.reroute(tool, args) } catch (e: app.fds.core.tool.ToolException) { throw Stop(asCommands(e.message)) } ?: (tool to args)
        val (ok, text) = by.call(id, a)
        if (!ok) throw Stop(asCommands(text))
        val r = try { Json.parseToJsonElement(text) as? JsonObject } catch (_: Exception) { null } ?: buildJsonObject { put("text", text) }
        if (r.str("withheld") == "true") throw Stop(asCommands(r.str("note")).ifEmpty { "这一步的结果没有交给你。" })
        return r
    }
    /** 屏幕动作：flag 是工具用来表示「真的做了」的字段；工具说没做就是没做，工具没核实的也照实写。 */
    private fun number(t: String) = t.trim('[', ']', '#').toIntOrNull()?.takeIf { it > 0 } ?: throw CommandError("编号写网页里 [ ] 中的数字，例如 fds browser click 12。")
    private fun page(r: JsonObject) = r.str("title") + "\n" + r.str("url") + "\n" + r.str("notice").let { if (it.isEmpty()) "" else "注意：$it\n" } + "\n" + r.str("text").let { if (r["part"] != null) asCommands(it) else it } + r.str("next_offset").let { if (it.isEmpty()) "" else "\n（还有内容。接着读：fds browser read --offset $it）" }
    private fun act(tool: String, args: JsonObject, flag: String, done: String, failed: String): String {
        val r = call(tool, args); if (r.str(flag) == "false") throw Stop(failed)
        val more = listOf("popup_closed", "note", "account").map { asCommands(r.str(it)) }.filter { it.isNotEmpty() }
        return done + (if (r.str("verified") == "false" && r.str("note").isEmpty()) "。系统已接受，效果还没核实" else "") + more.joinToString("") { if (said.add(it)) "\n$it" else "（同上）" } +
            if (r.str("needs_choice") == "true") "\n屏幕上要先选一项：" + r.arr("window_texts").joinToString("、") { (it as? JsonPrimitive)?.contentOrNull.orEmpty() } else ""
    }
    private fun o(vararg kv: Pair<String, Any?>) = buildJsonObject { for ((k, v) in kv) when (v) { null -> {}; is Int -> put(k, v); is Long -> put(k, v); is Boolean -> put(k, v); is JsonArray -> put(k, v); else -> put(k, v.toString()) } }
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.arr(k: String) = (this[k] as? JsonArray).orEmpty()

    private class Item(val name: String, val dir: Boolean, val bytes: Long, val same: String)
    private fun items(folder: String, by: Port = port): List<Item> {
        val out = ArrayList<Item>()
        while (true) {
            val r = call("fs.list", o("path" to real(folder), "offset" to out.size.takeIf { it > 0 }), by); val page = r.arr("items").mapNotNull { it as? JsonObject }
            page.mapTo(out) { Item(it.str("name"), (it["dir"] as? JsonPrimitive)?.booleanOrNull == true, (it["bytes"] as? JsonPrimitive)?.longOrNull ?: 0, it.str("same_as")) }
            val total = r.str("total").toIntOrNull() ?: return out
            if (page.isEmpty() || out.size >= total) return out
            if (out.size >= MAX_ITEMS) throw Stop("$folder/ 里有 $total 项，太多了，用 fds file find 按名字找。")
        }
    }

    /** 找不到时看看上一级有什么，把相近的名字告诉 AI。看不了就只报原来的错。 */
    private fun hint(path: String): String {
        val up = path.substringBeforeLast('/', ""); if (!up.startsWith(ROOT)) return ""
        val names = try { items(up, peek).map { it.name } } catch (_: Stop) { return "" }
        if (names.isEmpty()) return "\n$up/ 是空的。"
        val name = path.substringAfterLast('/')
        val near = names.filter { it.contains(name, true) || name.contains(it, true) || distance(it.lowercase(), name.lowercase()) <= maxOf(1, name.length / 3) }
        return if (near.isNotEmpty()) "\n是不是：" + near.take(5).joinToString("、") { "$up/$it" } else "\n$up/ 里有：" + names.take(20).joinToString("、") + if (names.size > 20) " 等 ${names.size} 项" else ""
    }
    private fun <T> at(path: String, block: () -> T): T = try { block() } catch (e: Stop) { throw Stop(path + "：" + e.message + if (MISSING.any { it in e.message.orEmpty() }) hint(path) else "") }

    private fun star(c: Char) = c == '*' || c == '?'
    /** 路径和通配符写得对不对，执行前先看，不等做到一半才报错。 */
    private fun check(w: CommandLine.Word) { val p = path(w.text); if (!w.quoted && p.substringBeforeLast('/').any(::star)) throw CommandError("通配符只能写在最后一级：${w.text}") }

    /** 一个来源：带 * 或 ? 时按上一级文件夹里的名字展开。 */
    private fun expand(w: CommandLine.Word): List<String> {
        val p = path(w.text); val name = p.substringAfterLast('/')
        if (w.quoted || name.none(::star)) return listOf(p)
        val up = p.substringBeforeLast('/')
        val re = Regex(name.map { when (it) { '*' -> ".*"; '?' -> "."; else -> Regex.escape(it.toString()) } }.joinToString(""), RegexOption.IGNORE_CASE)
        val all = at(up) { items(up) }; val hit = all.filter { re.matches(it.name) }.map { "$up/${it.name}" }
        if (hit.isEmpty()) throw Stop("$up/ 里没有符合 $name 的文件。" + if (all.isEmpty()) "它是空的。" else "里面有：" + all.take(20).joinToString("、") { it.name })
        return hit
    }

    /** 移动或复制。用 * 选中的里面有目标文件夹自己时跳过它。来源不止一个，或目标以 / 结尾，就放进目标文件夹；目标是已有文件夹时也放进去，和 mv 一样。 */
    private fun carry(tool: String, done: String, a: Args): String {
        val last = a.list.last()
        val dst = path(last.text); val from = a.list.dropLast(1).flatMap { w -> expand(w).let { if (it.size > 1) it - dst else it } }.distinct()
        var into = last.text.endsWith("/") || from.size > 1 || dst == ROOT
        val ok = ArrayList<String>()
        for (f in from) {
            if (ok.isNotEmpty() && late()) throw Stop("时间到了。已$done ${ok.size} 个到 $dst/：" + ok.joinToString("、") + "\n" + left(from.drop(ok.size)))
            val name = f.substringAfterLast('/')
            fun go(to: String) = call(tool, o("from" to real(f), "to" to real(to)))
            try {
                if (into) at(f) { go("$dst/$name") }
                else try { go(dst) } catch (e: Stop) {
                    if ("目标是已有的文件夹" !in e.message.orEmpty()) throw Stop(f + "：" + e.message + if ("不存在" in e.message.orEmpty()) hint(f) else "")
                    into = true; at(f) { go("$dst/$name") }
                }
                ok.add(name)
            } catch (e: Stop) { throw Stop((if (ok.isEmpty()) "" else "已$done：" + ok.joinToString("、") + "\n") + e.message + if (from.size > ok.size + 1) "\n还有 ${from.size - ok.size - 1} 个没有处理。" else "") }
        }
        return if (!into) "已$done：${from[0]} → $dst" else "已$done ${ok.size} 个到 $dst/：" + ok.joinToString("、")
    }

    private fun left(l: List<String>) = "还有 ${l.size} 个没有处理，请接着发：" + l.take(20).joinToString(" ") { if (' ' in it) "\"$it\"" else it } + if (l.size > 20) " 等" else ""

    private fun screen(r: JsonObject): String = buildString {
        if (r["package"] == null) return plain(r)
        append("前台应用：").append(r.str("package"))
        val els = r.arr("elements").mapNotNull { it as? JsonObject }; val labels = els.map { it.str("label") }.toSet()
        if (els.isNotEmpty()) append("\n可以点的（用 fds screen tap #编号）：")
        for (e in els) { append("\n#").append(e.str("n")).append(' ').append(e.str("label").ifEmpty { e.str("accessibility_description").ifEmpty { "（没有文字）" } }).append("  ").append(e.str("type"))
            if (e["checked"] != null) append(if (e.str("checked") == "true") "，已打开" else "，已关闭") }
        val texts = r.arr("texts").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.filter { it !in labels }
        if (texts.isNotEmpty()) append("\n其他文字：").append(texts.joinToString(" | "))
        if (r.str("truncated") == "true") append("\n内容太多，没有列全。往下滚动再读。")
    }

    private fun <T> table(l: List<T>, row: (T) -> JsonObject) = JsonArray(l.map(row)).toString()

    /** 没有专门排版的结果：一层字段直接写成几行，看得懂又不丢东西。 */
    private fun plain(r: JsonObject): String = r.str("text").ifEmpty { r.str("result") }.ifEmpty {
        r.entries.joinToString("\n") { (k, v) -> k + "：" + when (v) { is JsonPrimitive -> v.contentOrNull; is JsonArray -> v.joinToString("、") { (it as? JsonPrimitive)?.contentOrNull ?: it.toString() }; else -> v.toString() } } }

    /** 点击、长按的目标：#编号、坐标，或屏幕上的文字。 */
    private fun target(a: Args, coordinates: Boolean): Pair<Boolean, JsonObject> {
        val t = a.text(0); val nth = a.opts["nth"]?.let { it.toIntOrNull()?.takeIf { n -> n in 1..50 } ?: throw CommandError("--nth 要写 1 到 50 的数字。") }
        if (!a.list[0].quoted) {
            Regex("#(\\d+)").matchEntire(t)?.let { return false to o("element" to it.groupValues[1].toInt()) }
            Regex("(\\d+)[,，](\\d+)").matchEntire(t)?.let { return coordinates to o("x" to it.groupValues[1].toInt(), "y" to it.groupValues[2].toInt()) }
        }
        return false to o("text" to t, "index" to nth?.minus(1))
    }

    private fun build(a: Args): () -> String {
        val v = a.verb
        fun p(i: Int) = path(a.text(i))
        val json = "json" in a.opts
        fun int(k: String) = a.opts[k]?.let { it.toIntOrNull() ?: throw CommandError("--$k 要写数字。") }
        fun plain(w: CommandLine.Word) { if (!w.quoted && w.text.any(::star)) throw CommandError("目标不能有通配符。" + v.usage()) }
        fun point(s: String) = Regex("(\\d+)[,，](\\d+)").matchEntire(s)?.destructured?.let { (x, y) -> x.toInt() to y.toInt() } ?: throw CommandError("坐标要写成 x,y，例如 540,1200。" + v.usage())
        return when (v.noun + " " + v.name) {
            "file ls" -> { val d = if (a.list.isEmpty()) ROOT else p(0); { at(d) { items(d) }.let { l ->
                if (json) table(l) { o("name" to it.name, "path" to "$d/${it.name}", "dir" to it.dir, "bytes" to it.bytes.takeIf { _ -> !it.dir }) } else "$d/（" + (if (l.isEmpty()) "空" else "${l.size} 项") + "）" + l.joinToString("") { "\n" + it.name + if (it.dir) "/" else "  " + size(it.bytes) + if (it.same.isEmpty()) "" else "（内容和 ${it.same} 完全相同）" } } } }
            "file find" -> { val d = p(0); { at(d) { call("fs.search", o("path" to real(d), "query" to a.text(1).trim('*'))) }.let { r ->
                val l = r.arr("results").mapNotNull { it as? JsonObject }
                if (json) table(l) { o("name" to it.str("path").substringAfterLast('/'), "path" to "$ROOT/" + it.str("path").trimStart('/'), "dir" to (it.str("dir") == "true"), "bytes" to it.str("bytes").toLongOrNull()) }
                else if (l.isEmpty()) "$d/ 里没有名字含「${a.text(1).trim('*')}」的文件。" else "找到 ${r.str("count")} 个：" + l.joinToString("") { "\n$ROOT/" + it.str("path").trimStart('/') + if (it.str("dir") == "true") "/" else "  " + size(it.str("bytes").toLongOrNull() ?: 0) } + r.str("note").let { if (it.isEmpty()) "" else "\n$it" } } } }
            "file cat" -> { val app = installed(a.text(0)); val f = if (app == null) p(0) else a.text(0); val from = if ("entry" in a.opts || app?.second?.isNotEmpty() == true) a.opts["offset"]?.let { it.toLongOrNull() ?: throw CommandError("--offset 要写数字。") } else int("offset")?.toLong(); val page = int("page"); { at(f) { if (app != null) { if (app.second.isEmpty()) call("device.apk_resources", o("package" to app.first, "query" to a.opts["find"], "offset" to from)) else call("device.apk_asset", o("package" to app.first, "path" to app.second, "entry" to a.opts["entry"], "query" to a.opts["find"], "offset" to from)) } else if (a.opts["entry"] != null || a.opts["bytes"] != null) call("file.inspect", o("path" to real(f), "entry" to a.opts["entry"], "bytes" to a.opts["bytes"], "query" to a.opts["find"], "offset" to from)) else when (f.substringAfterLast('/').substringAfterLast('.', "").lowercase()) {
                    in PACKED -> call("file.inspect", o("path" to real(f), "query" to a.opts["find"], "offset" to from))
                    in IMAGES -> if (local) call("doc.read", o("path" to real(f))) else call("image.view", o("path" to real(f)))
                    else -> call("doc.read", o("path" to real(f), "offset" to from, "query" to a.opts["find"], "sheet" to page, "limit" to if (a.opts["find"] == null) 8000 else null)) } }.let { r ->
                if (r["snippets"] != null) return@let r.arr("snippets").joinToString("\n") { (it as? JsonPrimitive)?.contentOrNull.orEmpty() }.ifEmpty { "$f 里没有「${a.opts["find"]}」。" }
                if ("hex" in r) {
                    val next = r.str("next_offset").toLongOrNull()
                    if (json) return@let o("text" to plain(r), "next" to next).toString()
                    return@let plain(r) + (next?.let { "\n（保留原参数，接着读用 --offset $it）" } ?: "")
                }
                val text = r.str("text"); val total = r.str("total_chars").toIntOrNull(); val end = (r.str("offset").toIntOrNull() ?: 0) + text.length
                if (json) return@let o("text" to if (text.isEmpty() && r["text"] == null) plain(r) else text, "next" to end.takeIf { total != null && it < total && text.isNotEmpty() }).toString()
                if (text.isEmpty() && r["text"] == null) plain(r) else (r.str("info").let { if (it.isEmpty()) "" else "（" + it.replace("sheet=", "--page ") + "）\n" }) + text + if (total != null && end < total) "\n（共 $total 字，读到第 $end 字。接着读加 --offset $end）" else "" } } }
            "file hash" -> { a.list.forEach(::check); { val all = a.list.flatMap(::expand).distinct().map { f -> f to at(f) { call("fs.hash", o("path" to real(f))) }.str("sha256") }
                all.joinToString("\n") { it.second + "  " + it.first } + all.groupBy { it.second }.values.filter { it.size > 1 }.joinToString("") { g -> "\n内容完全相同：" + g.joinToString("、") { it.first.substringAfterLast('/') } } } }
            "file write" -> { val f = p(0); val c = a.body ?: a.text(1)
                if (!exact && a.body == null && "\\n" in c && '\n' !in c) throw CommandError("内容里写了 \\n，不会变成换行。多行内容这样写：\nfds file write ${a.text(0)} <<'EOF'\n第一行\n第二行\nEOF");
                { at(f) { call("fs.write", o("path" to real(f), "content" to c)) }; "已写入 $f（${c.length} 字）" } }
            "file replace" -> { val f = p(0); val all = "all" in a.opts;
                { val r = try { at(f) { call("fs.edit", o("path" to real(f), "find" to a.text(1), "replace" to a.text(2), "all" to true.takeIf { all })) } }
                    catch (e: Stop) { throw Stop(e.message.orEmpty().replace("就用全部替换", "就在命令最后加 --all")) }
                    "已把 $f 里的「${a.text(1).take(40)}」改成「${a.text(2).take(40)}」" + if (all) "，共 ${r.str("count")} 处" else "" } }
            "file mkdir" -> { val d = p(0); { try { call("fs.mkdir", o("path" to real(d))); "已新建文件夹 $d/" } catch (e: Stop) { if ("文件夹已存在" in e.message.orEmpty()) "文件夹已存在：$d/" else throw Stop(d + "：" + e.message) } } }
            "file mv" -> { a.list.forEach(::check); plain(a.list.last()); { carry("fs.move", "移动", a) } }
            "file cp" -> { a.list.forEach(::check); plain(a.list.last()); { carry("fs.copy", "复制", a) } }
            "file rm" -> { a.list.forEach(::check); { val all = a.list.flatMap(::expand).distinct(); val ok = ArrayList<String>()
                for (f in all) try { if (ok.isNotEmpty() && late()) throw Stop("时间到了。" + left(all.drop(ok.size))); at(f) { call("fs.delete", o("path" to real(f))) }; ok.add(f.substringAfterLast('/')) } catch (e: Stop) { throw Stop((if (ok.isEmpty()) "" else "已删除：" + ok.joinToString("、") + "\n") + e.message) }
                "已移进回收站 ${ok.size} 个，30 天内可恢复：" + ok.joinToString("、") } }
            "file open" -> { val f = p(0); { at(f) { call("fs.open", o("path" to real(f))) }; "已打开 $f" } }
            "app link" -> { val url = a.text(0); if (':' !in url) throw CommandError("链接要带前缀，例如 https://、geo:、market://。只是打开应用就用 fds app open。" + v.usage())
                val pkg = a.opts["app"]; if (pkg != null && '.' !in pkg) throw CommandError("--app 写包名，用 fds app list 查。");
                { act("device.open_link", o("url" to url, "package" to pkg), "launch_requested", "已请求打开 ${url.take(80)}", "没能打开这个链接。") } }
            "app settings" -> { val p = if (a.list.isEmpty()) "main" else a.text(0).lowercase().let { PAGES[it] ?: it }; if (p !in PAGES.values) throw CommandError("没有这一页。可以写：" + PAGES.values.joinToString("、") + "。");
                { act("device.open_settings", o("page" to p), "launch_requested", "已请求打开系统设置的 $p 页", "没能打开设置。") } }
            "app open" -> { val name = a.text(0); if ("://" in name) throw CommandError("打开链接用：fds app link \"$name\""); { val hit = apps(name)
                when { hit.isEmpty() -> throw Stop("手机上没有叫「$name」的应用。用 fds app list 查名字。")
                    hit.size > 1 -> throw Stop("「$name」对应不止一个应用，请写全名或包名：" + hit.take(8).joinToString("、") { it.first + "（" + it.second + "）" })
                    else -> act("device.open_app", o("package" to hit[0].second), "launch_requested", "已请求打开 ${hit[0].first}（${hit[0].second}）", "没能打开 ${hit[0].first}。") } } }
            "app list" -> ({ val q = if (a.list.isEmpty()) "" else a.text(0); val r = call("device.list_apps", o("query" to q.ifEmpty { null }))
                val l = r.arr("apps").mapNotNull { it as? JsonObject }.let { if (r.str("no_match_showing_all_apps") == "true" && json) emptyList() else it }
                if (json) table(l) { o("name" to it.str("label"), "package" to it.str("package")) }
                else if (l.isEmpty() || r.str("no_match_showing_all_apps") == "true") "没有名字含「$q」的应用。用 fds app list 看全部。"
                else l.joinToString("\n") { it.str("label") + "  " + it.str("package") } + if ((r.str("total").toIntOrNull() ?: 0) > l.size) "\n共 ${r.str("total")} 个，只列出前 ${l.size} 个，加上名字再查。" else "" })
            "screen read" -> ({ val r = call("screen.read", o()); if (!json) screen(r) else buildJsonObject {
                put("app", r.str("package")); put("texts", JsonArray(r.arr("texts")))
                put("items", buildJsonArray { r.arr("elements").mapNotNull { it as? JsonObject }.forEach { e -> add(o("n" to e.str("n").toIntOrNull(), "text" to e.str("label").ifEmpty { e.str("accessibility_description") },
                    "type" to e.str("type"), "on" to e["checked"]?.let { e.str("checked") == "true" })) } }) }.toString() })
            "user hand" -> { val s = int("seconds") ?: if (local) HELP_S else HELP_FAR_S; if (s !in 10..150) throw CommandError("--seconds 写 10 到 150。")
                val at = a.opts["at"]?.let { t -> Regex("#(\\d+)").matchEntire(t)?.let { o("element" to it.groupValues[1].toInt()) } ?: Regex("(\\d+)[,，](\\d+)").matchEntire(t)?.let { o("x" to it.groupValues[1].toInt(), "y" to it.groupValues[2].toInt()) } ?: o("text" to t) } ?: o();
                { val r = call("user.help", JsonObject(at + o("request" to a.text(0), "seconds" to if (local) s else minOf(s, HELP_FAR_S)))); if (r.str("done") != "true") throw Stop(r.str("note")); "用户做好了。先用 fds screen read 重新看屏幕。" } }
            "web get" -> { val url = a.text(0).let { if ("://" in it) it else "https://$it" }; val from = int("offset");
                { val r = call("web.fetch", o("url" to url, "offset" to from)); r.str("text") + r.str("next_offset").let { if (it.isEmpty()) "" else "\n（还有内容。接着读加 --offset $it）" } } }
            "browser open" -> { val url = a.text(0).let { if ("://" in it) it else "https://$it" }; { page(call("browser.open", o("url" to url))) } }
            "browser read", "browser find" -> { val from = int("offset"); val word = if (a.verb.name == "find") a.text(0) else a.opts["find"]; { page(call("browser.read", o("offset" to from, "find" to word))) } }
            "browser click" -> { val n = number(a.text(0)); { page(call("browser.click", o("n" to n))) } }
            "browser type" -> { val n = number(a.text(0)); val more = "append" in a.opts; { val r = call("browser.type", o("n" to n, "text" to a.text(1), "append" to if (more) true else null)); if (r.str("typed") != "true") throw Stop(r.str("note").ifEmpty { "没有填进去。" }); "已经填好，现在是「${r.str("now")}」。要提交再点按钮，或者 fds browser go enter。" } }
            "browser go" -> { val d = a.text(0).lowercase(); { val r = call("browser.go", o("action" to d)); if (r["moved"] != null) (if (r.str("moved") == "true") "翻了一屏。" else "没有动，已经到头。") + r.str("text").let { if (it.isEmpty()) "看画面用 fds browser shot，看文字用 fds browser read。" else "\n$it" } else page(r) } }
            "browser upload" -> { val n = number(a.text(0)); val f = p(1); { at(f) { page(call("browser.upload", o("n" to n, "path" to real(f)))) } } }
            "browser download" -> ({ val r = call("browser.download", o()); "已存到 ${r.str("path")}（${r.str("size")}）。" + r.str("note") })
            "browser shot" -> ({ "已截图：" + call("browser.shot", o()).str("path") })
            "browser close" -> ({ call("browser.close", o()); "页面关掉了，登录还在。" })
            "screen tap" -> { val (xy, t0) = target(a, true); val quick = "quick" in a.opts; if (quick && !xy) throw CommandError("--quick 只能和坐标一起用，例如 fds screen tap 500,800 --quick。")
                val t = if (quick) JsonObject(t0 + ("quick" to JsonPrimitive(true))) else t0; { act(if (xy) "screen.tap_point" else "screen.tap", t, "tapped", "已点 ${a.text(0)}", "没有点到 ${a.text(0)}。") } }
            "screen press" -> { val (_, t) = target(a, false); { act("screen.long_press", t, "pressed", "已长按 ${a.text(0)}", "没有长按到 ${a.text(0)}。") } }
            "screen type" -> ({ act("screen.type_text", o("text" to a.text(0)), "typed", "已输入「${a.text(0).take(40)}」", "没有输入成功。") })
            "screen scroll" -> { val d = (a.list.firstOrNull()?.text ?: "down").lowercase(); if (d !in setOf("up", "down")) throw CommandError("方向只能是 up 或 down。" + v.usage()); { act("screen.scroll", o("direction" to d), "scrolled", if (d == "down") "已向下翻一页" else "已向上翻一页", "没有滚动：已经到头，或这一屏不能滚动。") } }
            "screen swipe" -> { val s = point(a.text(0)); val e = point(a.text(1)); val ms = int("ms"); if (ms != null && ms !in 20..1500) throw CommandError("--ms 是滑多久，写 20 到 1500。"); { act("screen.swipe", o("x1" to s.first, "y1" to s.second, "x2" to e.first, "y2" to e.second, "duration_ms" to ms, "quick" to if ("quick" in a.opts) true else null), "swiped", "已滑动", "没有滑动成功。") } }
            "screen back" -> ({ act("screen.back", o(), "pressed", "已返回", "返回键没有生效。") })
            "screen home", "screen recents" -> ({ act("screen.nav", o("action" to v.name), "performed", if (v.name == "home") "已回到桌面" else "已打开最近任务", "系统没有执行。") })
            "screen wait" -> { val s = int("seconds"); { call("screen.wait_text", o("text" to a.text(0), "seconds" to s)).let { r -> if (r.str("appeared") == "false") throw Stop("等了一会儿，屏幕上还没有「${a.text(0)}」。用 fds screen read 看现在是什么。"); "屏幕上有「${a.text(0)}」了" } } }
            "screen ocr" -> ({ val r = call("screen.read_image", o()); val l = r.arr("items").mapNotNull { it as? JsonObject }
                if (json) table(l) { o("text" to it.str("text"), "x" to it.str("x").toIntOrNull(), "y" to it.str("y").toIntOrNull()) }
                else if (r["items"] == null) plain(r) else "前台应用：" + r.str("package") + if (l.isEmpty()) "\n图上没有认出文字。" else "\n图上的文字（要点就用 fds screen tap x,y）：" + l.joinToString("") { "\n" + it.str("text") + "  " + it.str("x") + "," + it.str("y") } })
            "screen own" -> { val d = (a.list.firstOrNull()?.text ?: "status").lowercase().let { mapOf("on" to "open", "off" to "close")[it] ?: it }; if (d !in setOf("open", "close", "status")) throw CommandError("只能写 open、close 或 status。" + v.usage());
                { val r = call("display.own", o("action" to d)); when { r.str("on") != "own" -> "现在用的是用户的屏幕。"; d == "open" -> "你有自己的屏幕了（${r.str("width")}×${r.str("height")}），之后的 fds screen 和 fds app open 都在上面。先打开要用的应用。" + r.str("note").let { if (it.isEmpty()) "" else "\n$it" }; else -> "现在用的是你自己的屏幕。" } } }
            "screen shot" -> ({ plain(call("screen.capture", o())) })
            "status " -> { val all = when (a.list.firstOrNull()?.text?.lowercase()) { null -> false; "history", "all", "log" -> true; else -> throw CommandError("后面只能写 history。" + v.usage()) }
                { plain(call("fds.status", if (all) o("history" to true) else o())) } }
            "undo " -> { val ids = a.list.map { it.text.removePrefix("#").toIntOrNull() ?: if (it.text == "list") null else throw CommandError("「${it.text}」不是编号。" + v.usage()) }
                if (ids.isEmpty() || ids == listOf(null)) ({ call("undo", o("action" to "list")).arr("changes").let { l -> if (l.isEmpty()) "没有可以撤回的改动。" else "最近的改动，撤回用 fds undo <编号>（可以写几个）：" + l.joinToString("") { "\n" + (it as? JsonPrimitive)?.contentOrNull } } })
                else ({ ids.joinToString("\n") { id -> "#$id " + plain(call("undo", o("action" to "restore", "id" to (id ?: throw CommandError("编号和 list 不能一起写。"))))) } }) }
            "wait " -> { val id = a.text(0).removePrefix("#").toIntOrNull() ?: throw CommandError("这里写请求的编号。要等屏幕上出现文字，用 fds screen wait。" + v.usage());
                { plain(call("approval.result", o("id" to id))) } }
            else -> throw CommandError("还没有实现：fds ${v.noun} ${v.name}")
        }
    }

    // ---- 写法 ----

    class Verb(val noun: String, val name: String, val args: String, val desc: String, val min: Int, val max: Int, val example: String,
               val alias: Set<String> = emptySet(), val options: Map<String, String> = emptyMap(), val body: Boolean = false, val harmless: String = "",
               /** 只看不改，能从只读入口执行。 */ val reads: Boolean = false,
               /** 不带值的选项。 */ val flags: Map<String, String> = emptyMap(),
               /** 最后一项是一句话，有空格也不用加引号。 */ val tail: Boolean = false) {
        val head get() = ("fds $noun $name").trim() + if (args.isEmpty()) "" else " $args"
        fun usage() = "\n写法：$head\n例如：$example"
        fun full() = "$head\n$desc" + (options + flags).entries.joinToString("") { (k, d) -> "\n  --$k  $d" } + "\n例如：$example"
    }

    companion object {
        private const val BUDGET_MS = 45_000L
        private const val MAX_ITEMS = 2_000
        /** 等用户动手多久。外部 AI 一次最多等中转站 110 秒，要留余地。 */
        private const val HELP_S = 120; private const val HELP_FAR_S = 40
        /** 工具的说明和报错里写的是工具名，换成对应的命令，AI 才知道下一步怎么写。 */
        private val COMMANDS = mapOf("screen.read_image" to "screen ocr", "screen.wait_text" to "screen wait", "screen.capture" to "screen shot", "screen.read" to "screen read", "screen.back" to "screen back",
            "screen.scroll" to "screen scroll", "screen.tap" to "screen tap", "device.open_app" to "app open", "device.list_apps" to "app list", "file.read" to "file cat", "doc.read" to "file cat", "file.list" to "file ls", "fs.list" to "file ls")
        private val TOOL = Regex("(?<![A-Za-z0-9_.])(?:screen|device|file|doc|fs|browser)\\.[a-z_]+")
        private fun asCommands(text: String) = TOOL.replace(text) { m -> COMMANDS[m.value]?.let { "fds $it" } ?: if (m.value.startsWith("browser.")) "fds " + m.value.replace('.', ' ') else m.value }
        const val ROOT = "/sdcard"
        private val HELP = setOf("help", "--help", "-h", "-help")
        private val MISSING = listOf("不存在", "找不到", "not_found")
        private val NOUNS = mapOf("files" to "file", "fs" to "file", "apps" to "app", "screens" to "screen", "ui" to "screen", "文件" to "file", "应用" to "app", "屏幕" to "screen", "system" to "sys", "shell" to "sys", "adb" to "sys", "系统" to "sys", "网页" to "web", "浏览器" to "browser", "http" to "web", "url" to "web", "撤回" to "undo", "error" to "status", "errors" to "status", "diag" to "status", "health" to "status", "状态" to "status")
        /** 要用 file.inspect 读的格式。 */
        private val PACKED = setOf("zip", "apk", "jar", "aar", "rwmod", "gguf", "7z", "npk", "ktx", "ktx2", "dds", "tar", "tgz", "gz", "bz2", "xz", "rar", "zst", "fdsmod", "ipa", "xapk", "apks", "db", "sqlite", "mp3", "mp4", "m4a", "wav", "flac", "ogg", "mkv", "webm", "mov")
        /** 系统设置里能一步打开的页面，中文名也认。 */
        private val PAGES = linkedMapOf("wifi" to "wifi", "蓝牙" to "bluetooth", "显示" to "display", "声音" to "sound", "电池" to "battery", "应用" to "apps", "存储" to "storage", "定位" to "location",
            "飞行模式" to "airplane", "日期" to "date", "无障碍" to "accessibility", "开发者选项" to "developer", "关于手机" to "about", "设置" to "main", "wlan" to "wifi")
        private val IMAGES = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")
        /** 手机存储以外的位置。 */
        private val OTHER = setOf("/data", "/system", "/vendor", "/proc", "/sys", "/dev", "/etc", "/mnt", "/apex", "/product", "/storage", "/root", "/tmp", "/home", "/usr", "/var")

        /** 给插件和脚本用：结果是一段 JSON，不用自己拆文字。 */
        private val JSON = mapOf("json" to "结果写成 JSON，给插件和脚本用")

        val VERBS = listOf(
            Verb("file", "ls", "[文件夹]", "列出文件夹里的内容，不写就是 /sdcard；内容完全相同的文件会标出来。", 0, 1, "fds file ls /sdcard/Download", setOf("list", "dir", "ll"), harmless = "lahA1", reads = true, flags = JSON),
            Verb("file", "find", "<文件夹> <名字>", "在文件夹和下级文件夹里按名字找。", 2, 2, "fds file find /sdcard 发票", setOf("search"), reads = true, flags = JSON),
            Verb("file", "cat", "<文件>", "读文件，什么格式都行：文字、Word、Excel、PDF、PPT、图片；压缩包（zip、7z、tar、gz、xz）、.npk 资源包、数据库列出里面有什么；音频视频、贴图给参数。已安装应用自带的资源写 安装包:包名/assets/…，只写 安装包:包名 就列出有什么。", 1, 1, "fds file cat /sdcard/Download/a.txt", setOf("read", "view", "show", "less", "head"),
                mapOf("offset" to "文字按字符，列表按项，条目 hex 按字节，从 0 开始", "find" to "只看含这个词的部分，压缩包按文件名找", "page" to "PDF 从第几页开始，Excel 看第几张表", "entry" to "压缩包、资源包里的哪一个，或数据库的哪张表", "bytes" to "按字节看，写 开始,长度，如 0,256"), reads = true, flags = JSON),
            Verb("file", "hash", "<文件…>", "算 SHA-256，看几个文件内容是不是完全相同。同一个文件夹里重复的，ls 会直接标出来。", 1, 100, "fds file hash /sdcard/Download/*.apk", setOf("sha256", "sha256sum", "md5", "md5sum", "cmp", "diff"), reads = true),
            Verb("file", "write", "<文件> <内容>", "写文件，同名会覆盖（旧内容自动备份，可撤回）。多行内容用 <<'EOF'。", 2, 2, "fds file write /sdcard/Download/a.txt <<'EOF'\n第一行\n第二行\nEOF", setOf("save", "create"), body = true),
            Verb("file", "replace", "<文件> <原文> <新文>", "把文件里的文字换掉。原文要一字不差；出现不止一次时，加 --all 全部换掉，或多写几个字只对上一处。", 3, 3, "fds file replace /sdcard/Download/a.txt \"周三下午\" \"周四下午\"", setOf("edit", "sub"), flags = mapOf("all" to "每一处都换")),
            Verb("file", "mkdir", "<文件夹>", "新建文件夹。", 1, 1, "fds file mkdir /sdcard/Download/安装包", harmless = "p"),
            Verb("file", "mv", "<来源…> <目标>", "移动或改名，来源可以写多个，也可以用 *。通配符 * 和 ? 只能写在最后一级。目标以 / 结尾表示放进这个文件夹，没有会自动新建。不会覆盖已有文件。", 2, 100, "fds file mv /sdcard/Download/*.apk /sdcard/Download/安装包/", setOf("move", "rename")),
            Verb("file", "cp", "<来源…> <目标>", "复制，来源可以写多个，也可以用 *，写法和 mv 相同。", 2, 100, "fds file cp /sdcard/Download/a.txt /sdcard/Documents/", setOf("copy"), harmless = "r"),
            Verb("file", "rm", "<文件…>", "移进回收站，30 天内可恢复。可以写多个，也可以用 *。", 1, 100, "fds file rm /sdcard/Download/a.txt", setOf("delete", "del", "remove"), harmless = "rf"),
            Verb("file", "open", "<文件>", "用手机上的应用打开给用户看。", 1, 1, "fds file open /sdcard/Download/a.pdf"),
            Verb("app", "open", "<应用名或包名>", "打开应用。", 1, 1, "fds app open 设置", setOf("launch", "start", "run")),
            Verb("app", "link", "<链接>", "一步打开应用里的某个页面，比打开应用再慢慢点快。地图 geo:0,0?q=地名、商店 market://details?id=包名、邮件草稿 mailto:地址、应用自己的网址都行。不确定链接怎么写就别猜。", 1, 1, "fds app link \"geo:0,0?q=米兰大教堂\"", setOf("url", "goto"), mapOf("app" to "指定由哪个应用打开，写包名")),
            Verb("app", "settings", "[页]", "一步打开系统设置的某一页，不写就是首页：wifi、bluetooth、display、sound、battery、apps、storage、location、airplane、date、accessibility、developer、about。", 0, 1, "fds app settings battery", setOf("setting", "config")),
            Verb("app", "list", "[名字]", "列出手机上的应用和包名。", 0, 1, "fds app list 微信", setOf("ls", "find", "search"), reads = true, flags = JSON),
            Verb("screen", "read", "", "看现在屏幕上有什么，可以点的会带编号。", 0, 0, "fds screen read", setOf("look", "show", "dump"), reads = true, flags = JSON),
            Verb("screen", "tap", "<文字|#编号|x,y>", "点屏幕。文字不在这一屏时会自动往下找。", 1, 1, "fds screen tap 关于手机", setOf("click", "touch"), mapOf("nth" to "有几个相同文字时点第几个"), flags = mapOf("quick" to "只点坐标，不核对结果，最快")),
            Verb("screen", "press", "<文字|#编号|x,y>", "长按。", 1, 1, "fds screen press #3", setOf("long", "longpress", "long-press", "hold"), mapOf("nth" to "有几个相同文字时长按第几个")),
            Verb("screen", "type", "<文字>", "在当前输入框里输入，会替换原有内容。", 1, 1, "fds screen type \"铁锈战争\"", setOf("input", "text"), tail = true),
            Verb("screen", "scroll", "[up|down]", "翻一页，不写就是向下。", 0, 1, "fds screen scroll down"),
            Verb("screen", "swipe", "<x1,y1> <x2,y2>", "从一点滑到另一点。", 2, 2, "fds screen swipe 540,1600 540,600", options = mapOf("ms" to "滑多久，20 到 1500 毫秒，不写是 400，加了 --quick 是 100"), flags = mapOf("quick" to "只滑，不核对结果，最快")),
            Verb("screen", "back", "", "返回上一页。", 0, 0, "fds screen back"),
            Verb("screen", "home", "", "回到桌面。", 0, 0, "fds screen home"),
            Verb("screen", "recents", "", "打开最近任务。", 0, 0, "fds screen recents"),
            Verb("screen", "wait", "<文字>", "等屏幕上出现这段文字，最多 15 秒。", 1, 1, "fds screen wait 加载完成", options = mapOf("seconds" to "最多等几秒，1 到 15"), reads = true, tail = true),
            Verb("screen", "ocr", "", "截图认出上面的文字和位置。计算器显示屏、游戏这类读不到文字的地方用它。", 0, 0, "fds screen ocr", setOf("text", "image", "readimage", "read_image"), reads = true, flags = JSON),
            Verb("screen", "shot", "", "截图，返回图片路径。", 0, 0, "fds screen shot", setOf("screenshot", "capture")),
            Verb("screen", "own", "[open|close|status]", "打开或关掉你自己的屏幕。打开后你的 fds screen 和 fds app open 都在那里，不占用户的屏幕，用户照常用手机。事情要好几步时先打开，做完关掉。", 0, 1, "fds screen own open && fds app open 计算器 && fds screen read", setOf("self", "virtual")),
            Verb("user", "hand", "<要他做什么>", "请用户亲手做一小步，等他做完。自己点不中、要输密码或过人机验证时用。不要请他替你付款或授权。", 1, 1, "fds user hand \"点一下圈住的图标\" --at 540,1200", setOf("do", "assist"), mapOf("at" to "圈出位置：屏幕上的文字、#编号或 x,y", "seconds" to "最多等几秒，10 到 150，不写是 $HELP_S")),
            Verb("browser", "open", "<网址>", "在 FDS 内置的电脑版浏览器里打开网页，用用户在里面登录过的账号，不占用户的屏幕。能点能填的前面有 [编号]。只要公开网页的文字用 fds web get 更快。", 1, 1, "fds browser open https://github.com", setOf("goto", "start")),
            Verb("browser", "read", "", "重新读现在这一页。", 0, 0, "fds browser read", setOf("look", "dump"), mapOf("find" to "只看含这个词的几行", "offset" to "从第几个字开始读"), reads = true),
            Verb("browser", "find", "<文字>", "在现在这一页里找，只返回含这个词的几行，比读整页省。", 1, 1, "fds browser find 登录", setOf("search", "grep"), reads = true, tail = true),
            Verb("browser", "click", "<编号>", "点网页里的一个东西。换了页面就返回新页面，没换就只说变化。", 1, 1, "fds browser click 12", setOf("tap")),
            Verb("browser", "type", "<编号> <文字>", "在输入框里填字，或在下拉里选一项。不会自动提交。", 2, 2, "fds browser type 3 \"要搜的字\"", setOf("fill", "input"), mapOf("append" to "接在原来的后面"), tail = true),
            Verb("browser", "go", "<down|up|back|forward|reload|enter|escape>", "翻一屏、后退、前进、重新载入、按回车、关掉弹层。", 1, 1, "fds browser go down"),
            Verb("browser", "upload", "<编号> <文件>", "点网页上「选文件」的地方，把手机里的一个文件交给它。每次都问用户。", 2, 2, "fds browser upload 7 /sdcard/Download/a.pdf", setOf("attach")),
            Verb("browser", "download", "", "网页说要下载时，把文件存进「下载/FDS」。每次都问用户。", 0, 0, "fds browser download", setOf("save")),
            Verb("browser", "shot", "", "截下现在这一屏，存进工作区。", 0, 0, "fds browser shot", setOf("capture", "screenshot")),
            Verb("browser", "close", "", "关掉你的页面，登录会留着。", 0, 0, "fds browser close"),
            Verb("web", "get", "<网址>", "读一个公开网页或接口的文字，不带登录信息。", 1, 1, "fds web get https://example.com", setOf("fetch", "read", "open", "curl"), mapOf("offset" to "从第几个字开始读"), reads = true),
            Verb("sys", "", "<系统命令>", "用高级权限执行一条系统命令，例如停用应用、限制后台、看电池。只认列出的写法。" + SystemCommand.list(), 1, 1, "fds sys pm disable-user --user 0 com.example.app"),
            Verb("on", "", "<设备> <命令>", "让用户的另一台手机执行一条 fds 命令，写法和本机一样；不写内容就列出有哪些设备。需要确认时弹窗在那台手机上。", 0, 100, "fds on 备用机 screen read"),
            Verb("status", "", "[history]", "FDS 自己的状态：每项权限和服务是否正常、上次怎样、什么时候变的、为什么、怎么恢复。只看不改。加 history 看全部变化记录。", 0, 1, "fds status", reads = true),
            Verb("undo", "", "[编号…]", "不写编号：列出最近的文件改动。写编号：撤回那几条。", 0, 20, "fds undo 12 13"),
            Verb("wait", "", "<编号>", "等用户回应一个还没回应的请求，返回它的结果，一次最多等 40 秒。编号写在那一步的输出里。", 1, 1, "fds wait 3", reads = true)
        )

        fun help(about: List<String> = emptyList(), verbs: List<Verb> = VERBS.filter { it.noun != "on" }): String {
            val n = about.firstOrNull()?.lowercase()?.let { NOUNS[it] ?: it }
            val own = verbs.filter { it.noun == n }
            if (own.size == 1 && own[0].name.isEmpty()) return own[0].full()
            if (own.isNotEmpty()) {
                about.getOrNull(1)?.let { v -> own.firstOrNull { it.name == v || v in it.alias }?.let { return it.full() } }
                return own.joinToString("\n") { it.head + "  — " + it.desc.substringBefore('。') } + "\n某一条的详细写法：fds $n <动作> --help"
            }
            return "FDS 命令。文件用手机上的真实路径（/sdcard/…），名字里有空格要加引号；多条命令用 && 或换行连接，前一条失败后面就不执行。\n" +
                verbs.joinToString("\n") { it.head + "  — " + it.desc.substringBefore('。') } +
                "\n点了或打开了什么之后想看结果，在后面接 && fds screen read。\n需要授权时手机会自己弹窗问用户，结果会写在输出里；用户拒绝就停下来问用户，不要换个写法再试。\n详细写法：fds <对象> <动作> --help"
        }

        /** 照 adb 的习惯写的 input …，换成这里的写法。意思一样，后面照常检查；对不上的原样留着，由后面报错。 */
        private fun shell(all: List<CommandLine.Word>): List<CommandLine.Word> {
            var w = all; for (p in listOf("adb", "shell")) if (w.firstOrNull()?.text == p) w = w.drop(1)
            if (w.firstOrNull()?.text != "input") return all
            val a = w.drop(2); fun plain(vararg t: String) = t.map { CommandLine.Word(it, false) }
            fun point(i: Int) = a[i].text + "," + a[i + 1].text
            val num = a.all { it.text.toIntOrNull() != null }
            return when (w.getOrNull(1)?.text) {
                "keyevent", "key" -> when (a.singleOrNull()?.text?.uppercase()?.removePrefix("KEYCODE_")) {
                    "HOME", "3" -> plain("screen", "home"); "BACK", "4" -> plain("screen", "back"); "APP_SWITCH", "187" -> plain("screen", "recents")
                    else -> throw CommandError("按键只有这几个：fds screen home（回桌面）、fds screen back（返回）、fds screen recents（最近任务）。")
                }
                "tap" -> if (a.size == 2 && num) plain("screen", "tap", point(0)) else all
                "swipe" -> if (a.size in 4..5 && num) plain("screen", "swipe", point(0), point(2)) + (if (a.size == 5) plain("--ms", a[4].text) else emptyList()) else all
                "text" -> if (a.isNotEmpty()) plain("screen", "type") + a else all
                else -> all
            }
        }

        /** 猜它想写什么：写漏了对象（fds ls），或拼错。 */
        private fun suggest(noun: String, verbs: List<Verb>): String {
            verbs.firstOrNull { it.name == noun || noun in it.alias }?.let { return "是不是：" + it.example.substringBefore('\n') + "\n写法：" + it.head }
            val kinds = verbs.map { it.noun }.distinct()
            return close(noun, kinds).ifEmpty { "可以用的对象：" + kinds.joinToString("、") + "。" } + "\n全部写法：fds help"
        }
        private fun close(word: String, all: List<String>): String = all.filter { distance(word, it) <= maxOf(1, it.length / 2) }.minByOrNull { distance(word, it) }?.let { "是不是 $it？" } ?: ""

        internal fun distance(a: String, b: String): Int {
            var row = IntArray(b.length + 1) { it }
            for (i in 1..a.length) { val next = IntArray(b.length + 1); next[0] = i
                for (j in 1..b.length) next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1); row = next }
            return row[b.length]
        }

        /** 统一成 /sdcard/…。认得常见写法；不在手机存储里的、带 .. 的直接说明，不去猜。 */
        /** 安装包:包名/assets/x → 包名、里面的路径；不是这种写法就是空。 */
        fun installed(raw: String): Pair<String, String>? = listOf("安装包:", "安装包：", "apk:").firstOrNull { raw.trimStart().startsWith(it) }
            ?.let { raw.trimStart().removePrefix(it).trim('/') }?.let { it.substringBefore('/') to it.substringAfter('/', "") }

        fun path(raw: String): String {
            var s = raw.trim().replace('\\', '/')
            for (pre in listOf("手机:", "手机：", "phone:", "file://")) if (s.startsWith(pre)) { s = s.removePrefix(pre); break }
            for (pre in listOf("/storage/emulated/0", "/storage/self/primary", "~", "\$HOME")) if (s == pre || s.startsWith("$pre/")) { s = ROOT + s.removePrefix(pre); break }
            if (s != ROOT && !s.startsWith("$ROOT/")) {
                // 不带斜杠的 files/… 是工作区里的文件；真要手机里叫 files 的文件夹，写 /sdcard/files
                if (s == "files" || s.startsWith("files/")) throw CommandError("$raw 是 FDS 工作区里的文件，不在手机存储里。用 file.read、file.list 这些工具处理；要用命令，先存到 /sdcard/ 下面。")
                s.trim('/').let { if (it == "repos" || it.startsWith("repos/")) throw CommandError("$raw 在 FDS 工作区里，不在手机存储里。用 file.list {\"path\":\"$it\"} 看文件，file.read {\"path\":\"…\"} 读文件。") }
                if (OTHER.any { s == it || s.startsWith("$it/") }) throw CommandError("$raw 不在手机存储里，不能访问。文件路径以 /sdcard/ 开头，例如 /sdcard/Download。")
                s = "$ROOT/" + s.trimStart('/')
            }
            val parts = s.split('/').filter { it.isNotEmpty() && it != "." }
            if (".." in parts) throw CommandError("路径里不能有 ..，请写完整路径：$raw")
            if (parts.any { p -> p.any(Char::isISOControl) }) throw CommandError("路径里有换行等特殊字符。")
            return "/" + parts.joinToString("/")
        }
        /** 交给工具的写法。 */
        private fun real(p: String) = if (p == ROOT) "/" else "/storage/emulated/0" + p.removePrefix(ROOT)

        private fun size(b: Long) = when { b < 1024 -> "$b B"; b < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f KB", b / 1024.0); b < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", b / 1048576.0); else -> String.format(java.util.Locale.US, "%.2f GB", b / 1073741824.0) }
    }
}
