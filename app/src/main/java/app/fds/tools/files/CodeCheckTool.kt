package app.fds.tools.files

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.device.CodeWorkspace
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** 纯逻辑的格式检查（和 Android 无关，方便单元测试）。 */
object FormatCheck {
    class Report(val kind: String, val errors: List<String>, val warnings: List<String>)

    fun detect(name: String, text: String): String {
        val n = name.lowercase()
        return when {
            n.endsWith(".py") -> "py"
            n.endsWith(".js") || n.endsWith(".mjs") || n.endsWith(".ts") || n.endsWith(".kt") || n.endsWith(".java") || n.endsWith(".lua") -> "js"
            n.endsWith(".html") || n.endsWith(".htm") -> "html"
            n.endsWith(".css") -> "css"
            n.endsWith(".json") -> "json"
            n.endsWith(".xml") -> "xml"
            n.endsWith(".csv") -> "csv"
            n.endsWith(".ini") || n.endsWith(".cfg") || n.endsWith(".conf") || n.endsWith(".properties") || n.endsWith(".rwmod") -> "ini"
            text.trimStart().startsWith("{") || text.trimStart().startsWith("[{") -> "json"
            text.trimStart().startsWith("<") -> "xml"
            Regex("""(?m)^\s*\[[^\]]+]\s*$""").containsMatchIn(text) -> "ini"
            else -> "text"
        }
    }

    fun check(kind: String, text0: String, spec: String? = null): Report {
        val err = ArrayList<String>()
        val warn = ArrayList<String>()
        var text = text0
        if (text.startsWith("﻿")) { warn.add("文件开头有 BOM 隐藏字符，有些程序读不了，建议去掉"); text = text.removePrefix("﻿") }
        val smart = text.count { it == '“' || it == '”' || it == '‘' || it == '’' }
        if (smart > 0) warn.add("发现 $smart 个中文弯引号（“ ” ‘ ’）：写代码/配置时通常应该是普通的 \" 和 '，请确认")
        when (kind) {
            "json" -> json(text, err)
            "xml" -> xml(text, err)
            "csv" -> csv(text, err, warn)
            "ini" -> ini(text, spec, err, warn)
            "py" -> { brackets(text, "#", null, err); py(text, err, warn) }
            "js" -> brackets(text, "//", "/*" to "*/", err)
            "css" -> brackets(text, null, "/*" to "*/", err)
            "html" -> html(text, err, warn)
            else -> {}
        }
        return Report(kind, err.take(30), warn.take(30))
    }

    /** 括号配对（跳过字符串和注释）。 */
    fun brackets(text: String, line: String?, block: Pair<String, String>?, err: MutableList<String>) {
        val st = ArrayList<Pair<Char, Int>>()
        var i = 0; var no = 1
        val open = "([{"; val close = ")]}"
        while (i < text.length && err.size < 10) {
            val c = text[i]
            if (c == '\n') { no++; i++; continue }
            if (line != null && text.startsWith(line, i)) { while (i < text.length && text[i] != '\n') i++; continue }
            if (block != null && text.startsWith(block.first, i)) {
                val e = text.indexOf(block.second, i + block.first.length)
                val end = if (e < 0) text.length else e + block.second.length
                no += text.substring(i, end).count { it == '\n' }; i = end; continue
            }
            if (c == '"' || c == '\'' || c == '`') {
                val triple = line == "#" && text.startsWith("$c$c$c", i)
                if (triple) {
                    val e = text.indexOf("$c$c$c", i + 3)
                    if (e < 0) { err.add("第 $no 行：三引号字符串没有结束"); return }
                    no += text.substring(i, e).count { it == '\n' }; i = e + 3; continue
                }
                var j = i + 1
                while (j < text.length && text[j] != c && (c == '`' || text[j] != '\n')) { if (text[j] == '\\') j++; j++ }
                if (j >= text.length || text[j] != c) { err.add("第 $no 行：引号 $c 没有配对"); i = j; continue }
                no += text.substring(i, j).count { it == '\n' }; i = j + 1; continue
            }
            val o = open.indexOf(c)
            if (o >= 0) st.add(c to no)
            val k = close.indexOf(c)
            if (k >= 0) {
                if (st.isEmpty()) err.add("第 $no 行：多了一个 $c")
                else { val (p, pl) = st.removeAt(st.size - 1); if (open.indexOf(p) != k) err.add("第 $no 行：$c 和第 $pl 行的 $p 对不上") }
            }
            i++
        }
        for ((p, pl) in st.takeLast(5)) err.add("第 $pl 行：$p 没有关上")
    }

    private fun py(text: String, err: MutableList<String>, warn: MutableList<String>) {
        var tabs = false; var spaces = false
        val head = Regex("""^\s*(def|class|if|elif|else|for|while|try|except|finally|with)\b.*""")
        for ((i, raw) in text.lines().withIndex()) {
            val ind = raw.takeWhile { it == ' ' || it == '\t' }
            if ('\t' in ind) tabs = true
            if (' ' in ind && raw.isNotBlank()) spaces = true
            val l = raw.substringBefore(" #").trimEnd()
            if (head.matches(l) && !l.endsWith(":") && !l.endsWith("(") && !l.endsWith(",") && !l.endsWith("\\") && !l.endsWith("[") && warn.size < 10)
                warn.add("第 ${i + 1} 行：可能漏了冒号 :：" + l.trim().take(40))
        }
        if (tabs && spaces) warn.add("缩进里 Tab 和空格混用，Python 很可能报错，统一用 4 个空格")
        warn.add("这是快速检查；要确认能跑，再用 code.exec 运行一次")
    }

    private val VOID = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "source", "track", "wbr", "!doctype", "p", "li", "option", "td", "tr", "th")

    private fun html(text0: String, err: MutableList<String>, warn: MutableList<String>) {
        val text = Regex("""(?s)<!--.*?-->""").replace(text0) { m -> "\n".repeat(m.value.count { it == '\n' }) }
        val st = ArrayList<Pair<String, Int>>()
        val tag = Regex("""<(/?)([a-zA-Z!][a-zA-Z0-9-]*)[^>]*?(/?)>""")
        var raw: String? = null
        for (m in tag.findAll(text)) {
            val name = m.groupValues[2].lowercase()
            val no = lineOf(text, m.range.first)
            if (raw != null) { if (m.groupValues[1] == "/" && name == raw) { raw = null; st.removeAt(st.size - 1) }; continue }
            if (name in VOID || m.groupValues[3] == "/") continue
            if (m.groupValues[1] == "/") {
                val idx = st.indexOfLast { it.first == name }
                if (idx < 0) { if (err.size < 10) err.add("第 $no 行：</$name> 前面没有对应的 <$name>") }
                else { for (u in st.subList(idx + 1, st.size)) if (err.size < 10) err.add("第 ${u.second} 行：<${u.first}> 没有关上"); while (st.size > idx) st.removeAt(st.size - 1) }
            } else {
                st.add(name to no)
                if (name == "script" || name == "style") raw = name
            }
        }
        for (u in st.takeLast(5)) err.add("第 ${u.second} 行：<${u.first}> 没有关上")
        if (!text0.contains("<meta charset", true) && text0.contains("<html", true)) warn.add("没写 <meta charset=\"utf-8\">，中文可能乱码")
    }

    private fun lineOf(text: String, offset: Int): Int = text.take(offset.coerceIn(0, text.length)).count { it == '\n' } + 1

    private fun json(text: String, err: MutableList<String>) {
        try {
            Json.parseToJsonElement(text)
        } catch (e: Exception) {
            val m = e.message ?: "格式不对"
            val off = Regex("""offset (\d+)""").find(m)?.groupValues?.get(1)?.toIntOrNull()
            err.add((if (off != null) "第 ${lineOf(text, off)} 行附近：" else "") + m.lineSequence().first().take(160))
        }
    }

    private fun xml(text: String, err: MutableList<String>) {
        try {
            val f = javax.xml.parsers.DocumentBuilderFactory.newInstance()
            try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (e: Exception) { }
            f.newDocumentBuilder().apply { setErrorHandler(null) }.parse(org.xml.sax.InputSource(java.io.StringReader(text)))
        } catch (e: org.xml.sax.SAXParseException) {
            err.add("第 ${e.lineNumber} 行：" + (e.message ?: "XML 格式不对").take(160))
        } catch (e: Exception) {
            err.add((e.message ?: "XML 格式不对").take(160))
        }
    }

    private fun csv(text: String, err: MutableList<String>, warn: MutableList<String>) {
        val rows = text.lines().filter { it.isNotBlank() }
        if (rows.isEmpty()) { err.add("文件是空的"); return }
        fun cols(l: String): Int {
            var n = 1
            var q = false
            for (c in l) { if (c == '"') q = !q else if (c == ',' && !q) n++ }
            if (q) n = -1
            return n
        }
        val head = cols(rows[0])
        var bad = 0
        for ((i, r) in rows.withIndex()) {
            val c = cols(r)
            if (c == -1) { err.add("第 ${i + 1} 行：引号没有配对"); bad++ }
            else if (c != head && bad < 10) { warn.add("第 ${i + 1} 行有 $c 列，表头是 $head 列"); bad++ }
        }
    }

    private fun ini(text: String, spec: String?, err: MutableList<String>, warn: MutableList<String>) {
        val low = spec?.lowercase()
        val unknown = LinkedHashSet<String>()
        var section = ""
        val sections = HashSet<String>()
        var keys = HashSet<String>()
        var inBlock = false
        var blockStart = 0
        fun known(word: String) { if (low != null && word.isNotEmpty() && !low.contains(word.lowercase())) unknown.add(word) }
        for ((i, raw) in text.lines().withIndex()) {
            val no = i + 1
            val line = raw.trim()
            val quotes = Regex("\"\"\"").findAll(raw).count()
            if (inBlock) { if (quotes % 2 == 1) inBlock = false; continue }
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue
            if (line.startsWith("[")) {
                if (!Regex("""^\[[^\[\]]+]$""").matches(line)) { err.add("第 $no 行：段名格式不对（方括号没配对或多了东西）：" + line.take(40)); continue }
                section = line.substring(1, line.length - 1).trim()
                if (!sections.add(section)) warn.add("第 $no 行：段 [$section] 重复出现，确认是不是故意的")
                keys = HashSet()
                known(section)
                continue
            }
            val eq = line.indexOfFirst { it == '=' || it == ':' || it == '＝' || it == '：' }
            if (eq < 0) { warn.add("第 $no 行：没有 = 或 :，可能漏写，或是上一行的延续：" + line.take(40)); continue }
            if (line[eq] == '＝' || line[eq] == '：') { err.add("第 $no 行：用了全角的“${line[eq]}”，应该是半角 = 或 :"); continue }
            val key = line.substring(0, eq).trim()
            if (key.isEmpty()) { err.add("第 $no 行：键名是空的"); continue }
            if (key.any { it.isWhitespace() }) warn.add("第 $no 行：键名里有空格：" + key.take(30))
            if (!keys.add(key)) warn.add("第 $no 行：同一段里键 $key 重复了")
            known(key)
            if (quotes % 2 == 1) { inBlock = true; blockStart = no }
        }
        if (inBlock) err.add("从第 $blockStart 行开始的 \"\"\" 多行内容没有结束")
        if (low != null && unknown.isNotEmpty()) {
            warn.add("规范卡里没有出现这些名字，可能写错或编造了，请逐个核对：" + unknown.take(20).joinToString("、"))
        }
    }
}

class CodeCheckTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "code.check", version = 1, name = "检查格式",
        description = "检查工作区里一个文件的格式：json、xml、csv、ini（含 .cfg/.rwmod 这类 键=值 / 键: 值 配置）。会报告出错的行号和可疑之处（全角符号、中文弯引号、重复的键或段、没结束的多行内容）。" +
            "传 spec（规范卡名字）时，还会列出“规范卡里根本没出现过”的键名和段名——很可能是写错或编造的。写完配置、模组、数据文件后先检查，通过再交给用户。装了「代码检查包」后还能查 py/js/kt/lua/html/css：括号引号配对、漏冒号、标签没关。写完代码交付前先查一遍。",

        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("path", buildJsonObject { put("type", "string"); put("maxLength", 120) })
                put("kind", buildJsonObject { put("type", "string"); put("enum", buildJsonArray { add("json"); add("xml"); add("csv"); add("ini"); add("py"); add("js"); add("html"); add("css") }) })
                put("spec", buildJsonObject { put("type", "string"); put("maxLength", 30) })
            })
            put("required", buildJsonArray { add("path") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 10_000, readOnly = true
    )

    private fun a(args: JsonObject, k: String) = (args[k] as? JsonPrimitive)?.contentOrNull

    override fun describeAction(arguments: JsonObject): String = "检查文件格式 " + (a(arguments, "path") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = CodeWorkspace.resolve(context, a(arguments, "path").orEmpty())
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, CodeWorkspace.missing(CodeWorkspace.root(context), a(arguments, "path").orEmpty()))
        if (f.length() > 3_000_000) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "文件太大，没法检查")
        val text = f.readText()
        val specName = a(arguments, "spec")?.trim().orEmpty()
        val spec = if (specName.isEmpty()) null else SpecCards.text(context, specName)
            ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有叫 $specName 的规范卡，先用 spec.list 看看")
        val kind = a(arguments, "kind") ?: FormatCheck.detect(f.name, text)
        if (kind in setOf("py", "js", "html", "css") && !app.fds.ExtPacks.installed(context, "check"))
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "还没装「代码检查包」：告诉用户去「我的 → 右上角齿轮 → 工具与扩展 → 编程环境与开发模式」里装一下；现在先用 code.exec 运行检查")
        if (kind == "text") return buildJsonObject {
            put("ok", true); put("kind", "text")
            put("note", "认不出格式，只做了通用检查；可以用 kind 指定 json/xml/csv/ini")
            put("warnings", buildJsonArray { for (w in FormatCheck.check("text", text).warnings) add(w) })
        }
        val r = FormatCheck.check(kind, text, spec)
        return buildJsonObject {
            put("ok", r.errors.isEmpty())
            put("kind", r.kind)
            put("lines", text.count { it == '\n' } + 1)
            put("errors", buildJsonArray { for (e in r.errors) add(e) })
            put("warnings", buildJsonArray { for (w in r.warnings) add(w) })
            if (spec != null) put("checked_against_spec", specName)
        }
    }
}
