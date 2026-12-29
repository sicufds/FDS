package app.fds.tools.device

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * 1.9.4 没电脑开发：以前在工作区搜代码、删文件都要现写 Python 脚本再点审批。
 * code.grep 只读、不弹窗；code.rm 只删 FDS 工作区里的文件（碰不到手机文件），每次任务问一次。
 */
object CodeSearch {
    private val TEXT_EXT = setOf("kt", "kts", "java", "py", "js", "ts", "json", "xml", "md", "txt", "ini", "cfg", "yml", "yaml", "gradle",
        "properties", "html", "css", "csv", "sql", "sh", "toml", "template", "rwmod_ini")

    fun isText(f: File): Boolean = f.extension.lowercase() in TEXT_EXT || (f.extension.isEmpty() && f.length() < 200_000)

    /** 纯逻辑：在一段文字里找匹配行，返回 (行号, 行)。 */
    fun matches(text: String, re: Regex, max: Int): List<Pair<Int, String>> {
        val out = ArrayList<Pair<Int, String>>()
        for ((i, line) in text.lineSequence().withIndex()) {
            if (re.containsMatchIn(line)) { out.add((i + 1) to line.trim().take(180)); if (out.size >= max) break }
        }
        return out
    }

    /** 纯逻辑：code.rm 不让删的（用户的原件、整个仓库）。 */
    fun isProtected(rel: String): Boolean {
        val r = rel.trim().trim('/')
        return r.isEmpty() || r == "files" || r == "repos" || r == "files/inbox" || r.startsWith("files/inbox/") ||
            (r.startsWith("repos/") && r.count { it == '/' } == 1)
    }

    /** 用户写的搜索词：先当正则，写错了就当普通文字。 */
    fun regexOf(p: String, ignoreCase: Boolean): Regex {
        val opts = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
        return try { Regex(p, opts) } catch (e: Exception) { Regex(Regex.escape(p), opts) }
    }
}

private fun sArg(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
private fun sStr(max: Int) = buildJsonObject { put("type", "string"); put("maxLength", max) }

class CodeGrepTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "code.grep", version = 1, name = "搜代码",
        description = "在编程工作区里搜文字（支持正则），返回 文件:行号: 那一行。找函数在哪定义、哪里用到某个名字时用它，不要写脚本去 grep。" +
            "pattern 必填；path 限定在某个文件夹（如 repos/仓库名/app/src）；glob 只搜某类文件（如 .kt）；max 最多几条（默认 60）。只读。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("pattern", sStr(200)); put("path", sStr(240)); put("glob", sStr(20))
                put("max", buildJsonObject { put("type", "integer") })
                put("ignore_case", buildJsonObject { put("type", "boolean") })
            })
            put("required", buildJsonArray { add("pattern") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 30_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "在编程工作区搜：" + sArg(arguments, "pattern")

    override fun execute(arguments: JsonObject): JsonObject {
        val pattern = sArg(arguments, "pattern")
        if (pattern.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "pattern 不能为空")
        val root = CodeWorkspace.root(context)
        val base = sArg(arguments, "path").let { if (it.isEmpty()) root else CodeWorkspace.resolve(context, it) }
        if (!base.exists()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "工作区里没有 " + sArg(arguments, "path"))
        val glob = sArg(arguments, "glob").trimStart('*').lowercase()
        val max = ((arguments["max"] as? JsonPrimitive)?.intOrNull ?: 60).coerceIn(1, 200)
        val ic = (arguments["ignore_case"] as? JsonPrimitive)?.contentOrNull == "true"
        val re = CodeSearch.regexOf(pattern, ic)
        val hits = ArrayList<String>()
        var files = 0
        val walk = if (base.isFile) sequenceOf(base) else base.walkTopDown().onEnter { it.name != ".git" && it.name != "build" && it.name != "__pycache__" }.filter { it.isFile }
        for (f in walk) {
            if (hits.size >= max) break
            if (glob.isNotEmpty() && !f.name.lowercase().endsWith(glob)) continue
            if (!CodeSearch.isText(f) || f.length() > 2_000_000) continue
            files++
            val text = try { f.readText() } catch (e: Exception) { continue }
            for ((n, line) in CodeSearch.matches(text, re, max - hits.size)) hits.add(CodeWorkspace.rel(context, f) + ":" + n + ": " + line)
        }
        return buildJsonObject {
            put("count", hits.size)
            put("searched_files", files)
            put("hits", JsonArray(hits.map { JsonPrimitive(it) }))
            if (hits.size >= max) put("note", "结果过多只给了前 $max 条，用 path / glob 缩小范围")
        }
    }
}

class CodeRemoveTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "code.rm", version = 1, name = "删工作区文件",
        description = "删除编程工作区里不要的文件或文件夹（临时脚本、没用的副本、大文件）。只管工作区，无法访问手机文件。" +
            "paths 给数组，一次最多 30 个。收集箱（files/inbox）和 repos/ 整个文件夹不能删。会先问用户。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("paths", buildJsonObject { put("type", "array"); put("items", sStr(240)); put("maxItems", 30) })
            })
            put("required", buildJsonArray { add("paths") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.ALWAYS, timeoutMs = 30_000, readOnly = false
    )

    private fun paths(a: JsonObject) = (a["paths"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }?.filter { it.isNotEmpty() }?.take(30) ?: emptyList()

    override fun describeAction(arguments: JsonObject): String {
        val ps = paths(arguments)
        return "删除编程工作区中的 " + ps.size + " 项（只是 FDS 自己的工作区，不碰手机文件）：" + ps.joinToString("、").take(300)
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val ps = paths(arguments)
        if (ps.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "paths 不能为空")
        val done = ArrayList<String>(); val skipped = ArrayList<String>()
        var freed = 0L
        for (p in ps) {
            if (CodeSearch.isProtected(p)) { skipped.add("$p（不能删）"); continue }
            val f = try { CodeWorkspace.resolve(context, p) } catch (e: Exception) { skipped.add("$p（路径不对）"); continue }
            if (!f.exists()) { skipped.add("$p（本来就没有）"); continue }
            val size = if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            if (f.deleteRecursively()) { done.add(p); freed += size } else skipped.add("$p（删不掉）")
        }
        return buildJsonObject {
            put("deleted", JsonArray(done.map { JsonPrimitive(it) }))
            if (skipped.isNotEmpty()) put("skipped", JsonArray(skipped.map { JsonPrimitive(it) }))
            put("freed_kb", freed / 1024)
        }
    }
}
