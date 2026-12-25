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
import kotlinx.serialization.json.put

// ---------------------------------------------------------------------------------------------
// 编程工作区：AI 在 FDS 私有的小文件夹里写多个文件、运行、跑测试、按报错的文件名和行号去改。
// 文件只存在 FDS 自己的目录里（碰不到手机上你的文件）；运行仍然在隔离环境（不能联网）。
// ---------------------------------------------------------------------------------------------

internal object CodeWorkspace {
    const val MAX_FILE = 60_000
    const val MAX_FILES = 500
    const val MAX_TOTAL = 20_000_000L

    /** 1.8.19：运行失败时给 AI 的话：报错 + 位置 + 那一行 + 输出末尾（失败前打印了什么）。 */
    fun failText(error: String, where: String, line: String, output: String): String {
        val sb = StringBuilder("代码运行出错：").append(error.take(600))
        if (where.isNotEmpty()) sb.append("\n位置：").append(where)
        if (line.isNotEmpty()) sb.append("\n那一行：").append(line.take(160))
        if (output.isNotBlank()) sb.append("\n出错前的输出（末尾）：\n").append(output.takeLast(1500))
        return sb.toString()
    }
    private val NAME = Regex("""[\w一-龥./-]+""")

    // 1.9.193：每个智能体用自己的工作区（见 Workspaces）；没划过的还是老的 code_ws
    fun root(ctx: Context): File = app.fds.Workspaces.root(ctx)

    fun resolve(ctx: Context, name: String): File {
        val n = name.trim().replace('\\', '/').trimStart('/')
        // 1.9.27：模组里的文件名常带空格、冒号、括号，以前一律拒绝。现在只拦控制字符和「..」这一层，是否出了工作区由下面的真实路径检查把关。
        if (n.isEmpty() || n.length > 400 || n.split('/').any { it == ".." } || n.any { it < ' ' || it == '\u007f' } || n.count { it == '/' } > 24) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "路径不对：不能有 .. 这一层、不能有换行等控制字符，最多 24 层文件夹")
        }
        val r = root(ctx)
        val f = File(r, n)
        if (!f.canonicalPath.startsWith(r.canonicalPath + File.separator)) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "路径不在工作区里")
        return f
    }

    /** 代码文件（不含 files/ 里的数据文件，也不含 repos/ 里拉下来的仓库：它们不占 AI 自己写代码的文件数上限）。要给 AI 看清单用 [listing]。 */
    fun all(ctx: Context): List<File> {
        val skip = File(root(ctx), "files").path + File.separator
        val repos = File(root(ctx), "repos").path + File.separator
        return root(ctx).walkTopDown().filter { it.isFile && !it.path.startsWith(skip) && !it.path.startsWith(repos) }.sortedBy { it.path }.toList()
    }

    fun rel(ctx: Context, f: File): String = f.relativeTo(root(ctx)).path.replace('\\', '/')

    /** 拉下来的仓库，按文件夹名。 */
    fun repos(root: File): List<String> = File(root, "repos").listFiles().orEmpty().filter { it.isDirectory }.map { it.name }.sorted()

    class Listing(val files: List<File>, val total: Int, /** 子文件夹 → 里面有几个文件；只在文件太多、改成只列一层时才有。 */ val dirs: List<Pair<File, Int>>)

    /** 仓库里 under 之下的文件。最多 max 个就全列；更多时只列这一层，免得只看到按字母排最前面的一小段。 */
    fun listing(root: File, under: String, query: String, max: Int = 200): Listing {
        val base = File(root, under)
        val all = base.walkTopDown().filter { it.isFile && !it.name.startsWith(".meta_") && (query.isEmpty() || it.relativeTo(root).path.contains(query, true)) }.sortedBy { it.path }.toList()
        if (all.size <= max || query.isNotEmpty() || !base.isDirectory) return Listing(all.take(max), all.size, emptyList())
        val here = all.groupBy { it.relativeTo(base).path.replace('\\', '/').substringBefore('/', "") }
        return Listing(here[""].orEmpty().take(max), all.size, here.filterKeys { it.isNotEmpty() }.map { (n, l) -> File(base, n) to l.size }.sortedBy { it.first.name })
    }

    /** 找不到文件时说清楚差在哪：写成了文件夹、漏了 repos/、还是名字不对。 */
    fun missing(root: File, name: String): String {
        val n = name.trim().replace('\\', '/').trim('/'); val f = File(root, n)
        // 调用前已经检查过；这里再拦一次，任何情况下都不列出工作区以外的名字
        if (n.split('/').any { it == ".." } || !f.canonicalPath.startsWith(root.canonicalPath)) return "路径不对：不能有 .. 这一层"
        if (f.isDirectory) return "$n 是文件夹。里面有：" + f.listFiles().orEmpty().sortedBy { it.name }.take(30).joinToString("、") { it.name + if (it.isDirectory) "/" else "" }.ifEmpty { "（空）" }
        val r = repos(root)
        if (File(root, "repos/$n").exists()) return "没有 $n。是不是 repos/$n？拉下来的仓库都在 repos/ 下面"
        r.firstOrNull { File(root, "repos/$it/$n").isFile }?.let { return "没有 $n。是不是 repos/$it/$n？" }
        // 从最深的、确实存在的那一级文件夹里给出名字
        var up = f.parentFile
        while (up != null && up != root && !up.isDirectory) up = up.parentFile
        if (up != null && up != root && up.path.startsWith(root.path)) { val at = up.relativeTo(root).path.replace('\\', '/')
            return "没有 $n。$at/ 里有：" + up.listFiles().orEmpty().sortedBy { it.name }.take(30).joinToString("、") { it.name + if (it.isDirectory) "/" else "" }.ifEmpty { "（空）" } }
        return "工作区里没有 $n，先用 file.list 看看有哪些" + if (r.isEmpty()) "" else "。拉下来的仓库：" + r.take(10).joinToString("、") { "repos/$it" }
    }

    /** 单个文件加载进“主程序”时，脚本里可用的小测试工具（一行，保证行号好算）。 */
    const val PRELUDE = "var __tests=[];function test(n,f){__tests.push([n,f])}function assert(c,m){if(!c)throw new Error(m||'assert 不成立')}" +
        "function assertEq(a,b,m){var x=JSON.stringify(a),y=JSON.stringify(b);if(x!==y)throw new Error((m||'assertEq')+'：期望 '+y+' 实际 '+x)}"

    const val EPILOGUE = ";(function(){if(!__tests.length)return;var p=0,fl=[];__tests.forEach(function(t){try{t[1]();p++}catch(e){fl.push(t[0]+'：'+e.message)}});" +
        "console.log('测试：通过 '+p+'/'+__tests.length+(fl.length?'；失败：\\n'+fl.join('\\n'):''));if(fl.length)throw new Error('有 '+fl.length+' 个测试没通过')})();"
}

private fun wsProps(vararg p: Pair<String, JsonObject>): JsonObject = buildJsonObject { for ((k, v) in p) put(k, v) }
private fun wsStr(max: Int): JsonObject = buildJsonObject { put("type", "string"); put("maxLength", max) }
private fun wsArg(a: JsonObject, k: String): String? = (a[k] as? JsonPrimitive)?.contentOrNull

class CodeWriteTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "code.write", version = 1, name = "写代码文件",
        description = "在编程工作区里写一个文件（已有同名文件会被覆盖）。工作区是 FDS 私有的小文件夹，碰不到手机里别的文件。" +
            "写多个文件时，把公共函数放在单独文件里，运行时用 code.exec 的 libs 先加载。单个文件最多 " + CodeWorkspace.MAX_FILE + " 字。" +
            "文件名如 main.js、util.js、test.js；JavaScript 不支持 require/import，文件按顺序拼起来运行。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", wsProps("path" to wsStr(240), "content" to wsStr(CodeWorkspace.MAX_FILE)))
            put("required", buildJsonArray { add("path"); add("content") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 5_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String = "在编程工作区写文件 " + (wsArg(arguments, "path") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val path = wsArg(arguments, "path").orEmpty()
        val content = wsArg(arguments, "content") ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "content 不能为空")
        // 1.9.37：历史里缩短过的参数被模型照抄回来（会变成语法错误），直接拦下并说清楚
        if (content.contains("这一步已经做完，原文")) throw ToolException(ErrorCodes.INVALID_ARGUMENTS,
            "content 里有「…（这一步已经做完，原文…省略）」，这是历史记录里的省略号，不是代码。请把完整的代码重新写出来（或先 code.read 读原文件）。")
        // 1.9.37：贴图换色/翻转先推 tex.edit（弱模型自己写图像代码容易把马也染色、绕远路）。同一段再发一次就放行
        val texLike = "PIL" in content && Regex("rgb_to_hsv|FLIP_LEFT_RIGHT|transpose\\(|recolor|染|换色|阵营色|purple|hue").containsMatchIn(content) &&
            "fds_texedit" !in content && "fds_tex" !in content
        // 每个任务只提醒一次（模型重发时常会改几个字，按内容判断会反复拦）
        val taskKey = System.currentTimeMillis() / 600_000L  // 十分钟内只提醒一次
        if (false && texLike && texNudged != taskKey) {  // 1.9.41：贴图不再是主线，不拦了
            texNudged = taskKey
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS,
                "先别自己写图像代码：换阵营色、换某个颜色、翻转、叠部件用 tex.edit 一步做完（自动切帧、跳过马和皮肤、锁调色板、出对比图）。" +
                "例：tex.edit {\"path\":\"files/xx.rwmod!单位文件夹/body.png\",\"cmds\":[{\"op\":\"阵营色\",\"color\":\"紫\"},{\"op\":\"翻转\"}]}。" +
                "tex.edit 做不到的再自己写：把这段一字不改再发一次 code.write 就会放行。")
        }
        val f = CodeWorkspace.resolve(context, path)
        val files = CodeWorkspace.all(context)
        val own = app.fds.Workspaces.currentIsExternal(context)   // 用户划给它的工作区：不设上限
        if (!own && !f.exists() && files.size >= CodeWorkspace.MAX_FILES) throw ToolException(ErrorCodes.EXECUTION_FAILED, "工作区文件太多了（最多 " + CodeWorkspace.MAX_FILES + " 个）")
        val total = files.filter { it.path != f.path }.sumOf { it.length() } + content.toByteArray().size
        if (!own && total > CodeWorkspace.MAX_TOTAL) {
            val big = files.sortedByDescending { it.length() }.take(3).joinToString("、") { CodeWorkspace.rel(context, it) + "(" + (it.length() / 1024) + "KB)" }
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "工作区代码区超过 20MB 上限。最大的是：$big。大文件（图片、压缩包、模组包）只能放 files/ 下；用 code.rm 删掉没用的副本。")
        }
        f.parentFile?.mkdirs()
        val existed = f.exists()
        f.writeText(content)
        return buildJsonObject {
            put("ok", true)
            put("path", CodeWorkspace.rel(context, f))
            put("chars", content.length)
            put("lines", content.count { it == '\n' } + 1)
            put("overwritten", existed)
        }
    }
}

@Volatile private var texNudged = 0L

class CodeListTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "code.ls", version = 1, name = "看代码工作区",
        description = "列出编程工作区里的代码文件（名字、字数），以及 files 文件夹里的数据文件（Excel、PDF、图片等，名字、字节数）。gh.pull 拉下来的仓库写 path=repos/仓库名 查看。想读代码文件用 code.read。",
        inputSchema = buildJsonObject {
            put("type", "object")
            // 1.9.103：可以只看某个文件夹、或名字里带某段字的（以前一律全列，搜「内测」也返回几百个）
            put("properties", buildJsonObject {
                put("path", buildJsonObject { put("type", "string"); put("description", "只列这个文件夹下的，如 files/内测") })
                put("query", buildJsonObject { put("type", "string"); put("description", "只列路径里带这段字的") })
            })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 5_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "查看编程工作区的文件"

    override fun execute(arguments: JsonObject): JsonObject = buildJsonObject {
        val under = wsArg(arguments, "path")?.trim()?.trimStart('/')?.trimEnd('/').orEmpty()
        val q = wsArg(arguments, "query")?.trim().orEmpty()
        val root = CodeWorkspace.root(context)
        fun put(files: List<File>) = put("files", buildJsonArray { for (f in files) add(buildJsonObject { put("path", CodeWorkspace.rel(context, f)); put("chars", f.length().toInt()) }) })
        if (under == "repos" || under.startsWith("repos/")) {
            CodeWorkspace.resolve(context, under)
            if (!File(root, under).exists()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, CodeWorkspace.missing(root, under))
            if (under == "repos" && q.isEmpty()) { val names = CodeWorkspace.repos(root)
                put("count", names.size); put("repos", buildJsonArray { for (n in names) add("repos/$n") }); return@buildJsonObject }
            val l = CodeWorkspace.listing(root, under, q)
            put("count", l.total); put(l.files)
            if (l.dirs.isNotEmpty()) { put("folders", buildJsonArray { for ((d, n) in l.dirs) add(CodeWorkspace.rel(context, d) + "/（$n 个文件）") }); put("note", "文件多，只列这一层。path 写下一级文件夹，或用 query 按名字找、grep 按内容找") }
            else if (l.total > l.files.size) put("note", "只列了前 ${l.files.size} 个；用 path 或 query 缩小范围")
            return@buildJsonObject
        }
        fun keep(rel: String) = (under.isEmpty() || rel == under || rel.startsWith("$under/")) && (q.isEmpty() || rel.contains(q, ignoreCase = true))
        val files = CodeWorkspace.all(context).filter { keep(CodeWorkspace.rel(context, it)) }
        put("count", files.size)
        if (files.size > 200) put("note", "只列了前 200 个；用 path 或 query 缩小范围")
        put("files", buildJsonArray {
            for (f in files.take(200)) add(buildJsonObject { put("path", CodeWorkspace.rel(context, f)); put("chars", f.length().toInt()) })
        })
        val data = File(CodeWorkspace.root(context), "files").walkTopDown().filter { it.isFile && keep(CodeWorkspace.rel(context, it)) }.sortedBy { it.path }.take(60).toList()
        put("data_files", buildJsonArray {
            for (f in data) add(buildJsonObject { put("path", CodeWorkspace.rel(context, f)); put("bytes", f.length()) })
        })
        // 仓库不在上面的清单里，不说明的话 AI 会以为没拉下来
        val repos = CodeWorkspace.repos(root)
        if (under.isEmpty() && repos.isNotEmpty()) {
            put("repos", buildJsonArray { for (n in repos) add("repos/$n") })
            if (q.isNotEmpty()) CodeWorkspace.listing(root, "repos", q, 100).let { l -> if (l.total > 0) put("repo_files", buildJsonArray { for (f in l.files) add(CodeWorkspace.rel(context, f)) }) }
        }
    }
}

class CodeReadTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "code.read", version = 1, name = "读代码文件",
        description = "读编程工作区里的一个文件（带行号，方便按报错行号去改）。大文件用 from_line/to_line 只读一段。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", wsProps("path" to wsStr(240),
                "from_line" to buildJsonObject { put("type", "integer"); put("minimum", 1) },
                "to_line" to buildJsonObject { put("type", "integer"); put("minimum", 1) }))
            put("required", buildJsonArray { add("path") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 5_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "读编程工作区的文件 " + (wsArg(arguments, "path") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = CodeWorkspace.resolve(context, wsArg(arguments, "path").orEmpty())
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, CodeWorkspace.missing(CodeWorkspace.root(context), wsArg(arguments, "path").orEmpty()))
        val all = f.readText().lines()
        val from = (wsArg(arguments, "from_line")?.toIntOrNull() ?: 1).coerceIn(1, maxOf(1, all.size))
        val to = (wsArg(arguments, "to_line")?.toIntOrNull() ?: all.size).coerceIn(from, maxOf(from, all.size))
        val numbered = (from..to).joinToString("\n") { i -> "" + i + "| " + all.getOrElse(i - 1) { "" } }
        val cut = numbered.length > CodeWorkspace.MAX_FILE
        return buildJsonObject {
            put("path", CodeWorkspace.rel(context, f)); put("total_lines", all.size)
            put("content", numbered.take(CodeWorkspace.MAX_FILE))
            if (cut) put("note", "太长被截断了：用 from_line/to_line 分段读")
        }
    }
}

/** code.edit：按“原文 → 新文”精确替换，适合改大文件里的几处（不用整份重写）。 */
class CodeEditTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "code.edit", version = 1, name = "修改代码文件",
        description = "在工作区的文件里做精确替换：edits 里每一项的 old 必须和文件里的原文一字不差、并且只出现一次（不够唯一就多带几行上下文），换成 new。可以一次改多处，按顺序执行，有一项对不上就一处都不改。改大文件优先用它，不要整份重写。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", wsProps("path" to wsStr(240), "edits" to buildJsonObject {
                put("type", "array"); put("maxItems", 20)
                put("items", buildJsonObject {
                    put("type", "object")
                    put("properties", wsProps("old" to wsStr(20_000), "new" to wsStr(40_000)))
                    put("required", buildJsonArray { add("old"); add("new") })
                })
            }))
            put("required", buildJsonArray { add("path"); add("edits") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 10_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String = "修改工作区文件 " + (wsArg(arguments, "path") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = CodeWorkspace.resolve(context, wsArg(arguments, "path").orEmpty())
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, CodeWorkspace.missing(CodeWorkspace.root(context), wsArg(arguments, "path").orEmpty()))
        val edits = (arguments["edits"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
        if (edits.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "edits 不能为空")
        var text = f.readText()
        val lines = ArrayList<Int>()
        for ((i, e) in edits.withIndex()) {
            val old = wsArg(e, "old").orEmpty()
            val new = wsArg(e, "new") ?: ""
            if (old.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "第 ${i + 1} 处：old 不能为空")
            var first = text.indexOf(old)
            var oldUsed = old
            if (first < 0) {
                // 1.9.42：只差在行首行尾空格（缩进写错、多了空格）时，按行对齐找，唯一就直接改
                val fuzzy = fuzzyFind(text, old)
                if (fuzzy != null) { first = fuzzy.first; oldUsed = fuzzy.second }
                else throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "第 ${i + 1} 处：文件里找不到这段原文；一处都没改。" + nearestHint(text, old))
            }
            if (text.indexOf(oldUsed, first + 1) >= 0) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "第 ${i + 1} 处：这段原文出现了不止一次，多带几行上下文让它唯一；一处都没改")
            lines.add(text.substring(0, first).count { it == '\n' } + 1)
            text = text.substring(0, first) + new + text.substring(first + oldUsed.length)
        }
        f.writeText(text)
        return buildJsonObject {
            put("ok", true); put("path", CodeWorkspace.rel(context, f)); put("edits", edits.size)
            put("near_lines", buildJsonArray { for (l in lines) add(l) })
            put("total_lines", text.count { it == '\n' } + 1)
        }
    }
}

/** 按行去掉首尾空格后匹配；只有唯一一处对得上才算。返回 (开始位置, 文件里的真实原文)。 */
internal fun fuzzyFind(text: String, old: String): Pair<Int, String>? {
    val want = old.trim('\n').lines().map { it.trim() }
    if (want.isEmpty() || want.all { it.isEmpty() }) return null
    val lines = text.split('\n')
    val offs = IntArray(lines.size + 1); for (k in lines.indices) offs[k + 1] = offs[k] + lines[k].length + 1
    var hit = -1
    for (s in 0..lines.size - want.size) {
        if ((0 until want.size).all { lines[s + it].trim() == want[it] }) { if (hit >= 0) return null; hit = s }
    }
    if (hit < 0) return null
    val start = offs[hit]; val end = offs[hit + want.size] - 1
    return start to text.substring(start, end.coerceAtMost(text.length))
}

/** 找不到时告诉模型最像的是哪一行，省得它再整篇 code.read。 */
internal fun nearestHint(text: String, old: String): String {
    val key = old.lines().map { it.trim() }.firstOrNull { it.length >= 4 } ?: return "先 code.read 看准再改。"
    val lines = text.lines()
    fun score(l: String): Int { val t = l.trim(); var n = 0; while (n < t.length && n < key.length && t[n] == key[n]) n++; return n }
    val best = lines.indices.maxByOrNull { score(lines[it]) } ?: return "先 code.read 看准再改。"
    if (score(lines[best]) < 4) return "文件里没有像「" + key.take(40) + "」的行，可能已经改过了；先 code.read 看看现在的内容。"
    val from = (best - 2).coerceAtLeast(0); val to = (best + 3).coerceAtMost(lines.size)
    return "最像的在第 ${best + 1} 行，那里现在是：\n" + (from until to).joinToString("\n") { "${it + 1}| " + lines[it].take(160) } + "\n照这个原文重写 old。"
}

internal class CodeExecTool(private val context: Context) : Tool, FdsScript.Runner {
    override val descriptor = ToolDescriptor(
        id = "code.exec", version = 1, name = "运行工作区代码",
        description = "跑代码。最常用：直接把 Python 代码放在 code 里（不写 main），一步运行，用 print 输出。写成文件的程序就传 main。代码里可以 import fds 直接用手机：fds.file.ls('/sdcard/Download') 得到列表，fds.file.cat、fds.file.write、fds.file.mv、fds.app.open、fds.screen.read、fds.screen.tap、fds.browser.open 和 fds 命令一一对应，fds.import_file(手机路径) 拷进工作区，fds.export_file(名字, 手机路径) 存回去；每一步照常按权限执行，失败抛 fds.FdsError。main 以 .py 结尾就用内置 Python 3 运行（工作区里的其他 .py 可以直接 import；open() 只能读写工作区，不能联网、不能起子进程，改动在跑完后写回，超时的不写；标准库和 openpyxl、pypdf、PIL(Pillow) 可用，没有 numpy；用户装了 Python 加料包时还有 bs4、tabulate、dateutil、markdown（import 失败就是没装）；大文件只写在 files/ 下；一次脚本尽量多做事（把要查的东西一次全打印出来），别每次只查一点；测试用 assert 或 unittest，unittest 记得写 unittest.main(exit=False)；出错给文件名和行号）；否则按下面的 JavaScript 方式运行：先按顺序加载 libs 里的文件，再运行 main。同步代码，不能联网，10 秒上限；用 console.log 输出，return 返回结果。" +
            "内置小测试：test('名字', function(){ assertEq(实际, 期望) })，也可以用 assert(条件, 说明)；运行结束会自动汇总“通过 x/y”，失败会列出原因。" +
            "出错时返回报错所在的文件名、行号和那一行的内容：照着改，改完再运行，直到通过。每次运行前都会请用户确认。" +
            "临时查一下、跑一次就丢的小脚本：直接把代码放在 code 里（main 可以不写，默认 _run.py），写文件和运行一步完成，不用先 code.write。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", wsProps(
                "main" to wsStr(80),
                "code" to wsStr(60_000),
                "libs" to buildJsonObject { put("type", "array"); put("items", wsStr(80)); put("maxItems", 8) },
                "purpose" to wsStr(120)
            ))
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER, timeoutMs = 30_000, readOnly = false
    )

    /** 入口拿到登记号以后，在 Core 外面运行（见 [FdsScript]）。 */
    override fun runFds(job: FdsScript.Job, totalMs: Long, host: FdsScript.Host): JsonObject = FdsScript.run(context, job, totalMs, host)

    private fun libs(a: JsonObject): List<String> = (a["libs"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()

    private fun mainOf(a: JsonObject): String = wsArg(a, "main")?.trim().orEmpty().ifEmpty { if (!wsArg(a, "code").isNullOrBlank()) "_run.py" else "" }

    override fun describeAction(arguments: JsonObject): String {
        val purpose = wsArg(arguments, "purpose")?.trim().orEmpty()
        val l = libs(arguments)
        val inline = wsArg(arguments, "code")?.trim()
        val snippet = if (!inline.isNullOrEmpty()) "\n代码开头：\n" + inline.take(260) else try {
            CodeWorkspace.resolve(context, wsArg(arguments, "main").orEmpty()).takeIf { it.isFile }?.readText()?.trim()?.take(260)?.let { "\n代码开头：\n" + it } ?: ""
        } catch (e: Exception) { "" }
        return "运行工作区代码 " + (wsArg(arguments, "main") ?: "") + (if (l.isNotEmpty()) "（先加载 " + l.joinToString("、") + "）" else "") +
            (if (purpose.isNotEmpty()) "（$purpose）" else "") + "。它在隔离环境里运行，不能联网，碰不到你手机里的文件。" + snippet
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val mainName = mainOf(arguments)
        if (mainName.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "main 和 code 至少给一个")
        val inline = wsArg(arguments, "code")?.takeIf { it.isNotBlank() }
        inline?.let { src ->
            if (src.contains("这一步已经做完，原文")) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "code 里有历史记录的省略号，请写完整代码")
            if (!mainName.endsWith(".py")) {
                val f = CodeWorkspace.resolve(context, mainName); f.parentFile?.mkdirs(); f.writeText(src)
            }
        }
        if (mainName.endsWith(".py")) {
            val f = CodeWorkspace.resolve(context, mainName)
            if (inline == null && !f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "工作区里没有 $mainName，先用 code.write 写好，或用 code.ls 看看有哪些")
            if (FdsScript.uses(inline ?: try { f.readText() } catch (_: Exception) { "" }))
                return FdsScript.offer(CodeWorkspace.root(context).path, CodeWorkspace.rel(context, f), inline)
            val j = PySandbox.run(context, CodeWorkspace.root(context).path, CodeWorkspace.rel(context, f), 20_000, inlineSource = inline)
            val src = try { f.readText() } catch (e: Exception) { "" }
            val touchesPhone = Regex("""["'](/storage/|/sdcard)""").containsMatchIn(src)
            val r = FdsScript.result(j)
            return if (!touchesPhone) r else JsonObject(mapOf("warning" to JsonPrimitive("代码在隔离区里运行，open() 读写不了手机存储（/storage、/sdcard）。读写手机文件：代码里 import fds，用 fds.file.cat(路径)、fds.file.write(路径, 内容)；表格、图片这类用 fds.import_file(路径) 拷进来，做好再 fds.export_file(名字, 手机路径)。")) + r)
        }
        val order = libs(arguments) + mainName
        val sb = StringBuilder()
        val starts = ArrayList<Pair<Int, String>>()
        var line = 1
        for (name in order) {
            val f = CodeWorkspace.resolve(context, name)
            if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "工作区里没有 $name，先用 code.write 写好，或用 code.ls 看看有哪些")
            val remaining = 2 * 1024 * 1024 - sb.length
            if (remaining <= 0 || f.length() > remaining) throw ToolException(ErrorCodes.EXECUTION_FAILED, "JS 脚本和库合计过大")
            val text = f.inputStream().bufferedReader().use { reader ->
                val chars = CharArray(8192)
                buildString {
                    while (true) {
                        val count = reader.read(chars)
                        if (count < 0) break
                        if (length + count > remaining) throw ToolException(ErrorCodes.EXECUTION_FAILED, "JS 脚本和库合计过大")
                        append(chars, 0, count)
                    }
                }
            }
            starts.add(line to CodeWorkspace.rel(context, f))
            sb.append(text)
            if (!text.endsWith("\n")) sb.append('\n')
            line += text.count { it == '\n' } + (if (text.endsWith("\n")) 0 else 1)
        }
        val totalLines = line - 1
        val srcLines = sb.toString().lines()
        val r = JsSandbox.run(context, CodeWorkspace.PRELUDE + "\n" + sb + CodeWorkspace.EPILOGUE, 10_000, null, 4000)
        if (!r.ok) {
            val m = Regex("""<anonymous>:(\d+):(\d+)""").find(r.stack)
            val u = (m?.groupValues?.get(1)?.toIntOrNull() ?: -1) - 3
            val st = if (u in 1..totalLines) starts.lastOrNull { it.first <= u } else null
            throw ToolException(ErrorCodes.EXECUTION_FAILED, CodeWorkspace.failText(r.error ?: "运行失败",
                if (st != null) st.second + " 第 " + (u - st.first + 1) + " 行" else "",
                if (st != null) srcLines.getOrElse(u - 1) { "" }.trim() else "", r.output))
        }
        return buildJsonObject {
            put("ok", r.ok)
            if (r.output.isNotEmpty()) put("output", if (r.output.length <= 4000) r.output else r.output.take(1500) + "\n…（中间省略）…\n" + r.output.takeLast(2500))
            if (r.result != null) put("result", r.result.take(4000))
            if (r.error != null) {
                put("error", r.error)
                val m = Regex("""<anonymous>:(\d+):(\d+)""").find(r.stack)
                val u = (m?.groupValues?.get(1)?.toIntOrNull() ?: -1) - 3
                if (u in 1..totalLines) {
                    val st = starts.lastOrNull { it.first <= u }
                    if (st != null) {
                        put("where", st.second + " 第 " + (u - st.first + 1) + " 行")
                        put("source_line", srcLines.getOrElse(u - 1) { "" }.trim().take(160))
                    }
                } else if (r.error.contains("SyntaxError")) {
                    put("hint", "语法错误，浏览器没给出行号：检查括号、引号是否配对，不要用 import/require/async。")
                }
            }
        }
    }
}
