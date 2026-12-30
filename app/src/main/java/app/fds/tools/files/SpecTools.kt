package app.fds.tools.files

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.device.CodeWorkspace
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 规范卡：用户存下来的“语法/格式/接口说明”（比如某个游戏模组的 ini 写法）。
 * AI 写代码或配置前先读，写完用 code.check 对照检查——这样它不用靠记忆编键名。只存在手机里。
 */
internal object SpecCards {
    const val MAX_CARDS = 30
    const val MAX_CHARS = 120_000
    private val NAME = Regex("""[\w一-龥-]{1,30}""")

    /** 给提示词用：有哪些卡（不用 Context）。 */
    @Volatile
    var names: List<String> = emptyList()

    private fun dir(c: Context) = File(c.applicationContext.filesDir, "specs").also { it.mkdirs() }

    fun refresh(c: Context) {
        names = try {
            dir(c).listFiles()?.filter { it.name.endsWith(".txt") }?.map { it.name.removeSuffix(".txt") }?.sorted() ?: emptyList()
        } catch (e: Exception) { emptyList() }
    }

    fun file(c: Context, name: String): File {
        val n = name.trim()
        if (!NAME.matches(n)) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "规范卡名字只能用字母、数字、下划线、横杠和中文，最长 30 个字")
        return File(dir(c), "$n.txt")
    }

    fun text(c: Context, name: String): String? = try { file(c, name).takeIf { it.isFile }?.readText() } catch (e: ToolException) { null }

    /** 纯逻辑：上传的文件名 → 规范卡名（只留能用的字，重名加 -2、-3）。 */
    fun cardName(fileName: String, exists: (String) -> Boolean): String {
        val base = fileName.substringAfterLast('/').substringBeforeLast('.').replace(Regex("[^\\w一-龥-]"), "_").trim('_').take(26).ifEmpty { "规范" }
        var n = base
        var i = 2
        while (exists(n)) { n = "$base-$i"; i++ }
        return n
    }

    /** 把上传的文件读成文字：文字/Word/Excel/PPT/网页/电子书/zip 直接读，PDF 在手机上识别（最多 30 页）。读不出来是 null。 */
    /** note：哪些内容没读进来。读全了为空。 */
    class Upload(val text: String, val note: String)
    fun readUpload(f: File): Upload? {
        if (f.extension.lowercase() != "pdf") return app.fds.ProjectFileOps.textOf(f)?.takeIf { it.isNotBlank() }?.let { upload(it, 0, 0) }
        val (t, total) = app.fds.ProjectFileOps.pdfText(f, 0, PDF_PAGES); val none = t.split(NO_TEXT).size - 1
        return if (none >= minOf(total, PDF_PAGES)) null else upload(t, total, none)
    }
    internal fun upload(text: String, pages: Int, blank: Int) = Upload(text, listOfNotNull(
        if (pages > PDF_PAGES) "共 $pages 页，仅读取前 $PDF_PAGES 页" else null, if (blank > 0) "$blank 页未识别到文字" else null,
        if (text.length > MAX_CHARS) "共 ${text.length} 字，仅保存前 $MAX_CHARS 字" else null).joinToString("，"))
    private const val PDF_PAGES = 30
    const val NO_TEXT = "（该页未识别到文字）"

    /** 存成一张规范卡，返回卡名。 */
    fun saveUpload(c: Context, fileName: String, text: String): String {
        val n = cardName(fileName) { File(dir(c), "$it.txt").exists() }
        File(dir(c), "$n.txt").writeText(text.take(MAX_CHARS))
        refresh(c)
        return n
    }
}

private fun sArg(a: JsonObject, k: String): String? = (a[k] as? JsonPrimitive)?.contentOrNull
private fun sStr(max: Int): JsonObject = buildJsonObject { put("type", "string"); put("maxLength", max) }
private fun sProps(vararg p: Pair<String, JsonObject>): JsonObject = buildJsonObject { for ((k, v) in p) put(k, v) }
private fun sSchema(props: JsonObject, vararg required: String): JsonObject = buildJsonObject {
    put("type", "object"); put("properties", props)
    put("required", buildJsonArray { for (r in required) add(r) })
    put("additionalProperties", false)
}

class SpecListTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "spec.list", version = 1, name = "看规范卡",
        description = "列出用户存下来的规范卡（语法/格式/接口说明）及字数。写代码、配置、模组前先看有没有相关的。",
        inputSchema = sSchema(buildJsonObject { }),
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 5_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "查看规范卡列表"

    override fun execute(arguments: JsonObject): JsonObject {
        SpecCards.refresh(context)
        return buildJsonObject {
            put("count", SpecCards.names.size)
            put("cards", buildJsonArray {
                for (n in SpecCards.names) add(buildJsonObject { put("name", n); put("chars", SpecCards.text(context, n)?.length ?: 0) })
            })
        }
    }
}

class SpecReadTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "spec.read", version = 1, name = "读规范卡",
        description = "读一张规范卡。文档大的时候传 query（几个关键词，空格分开），只返回含这些词的行和上下文，省 token；不传 query 返回开头约 12000 字，可用 offset 往后翻。",
        inputSchema = sSchema(sProps("name" to sStr(30), "query" to sStr(100),
            "offset" to buildJsonObject { put("type", "integer"); put("minimum", 0) }), "name"),
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 5_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "读规范卡 " + (sArg(arguments, "name") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val name = sArg(arguments, "name").orEmpty()
        val text = SpecCards.text(context, name) ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有该规范卡，请先用 spec.list 查看")
        val q = sArg(arguments, "query")?.trim().orEmpty()
        if (q.isNotEmpty()) {
            val words = q.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val lines = text.lines()
            val keep = BooleanArray(lines.size)
            for ((i, l) in lines.withIndex()) {
                val low = l.lowercase()
                if (words.any { low.contains(it) }) for (j in maxOf(0, i - 2)..minOf(lines.size - 1, i + 2)) keep[j] = true
            }
            val sb = StringBuilder()
            var last = -2
            for (i in lines.indices) {
                if (!keep[i]) continue
                if (i != last + 1) sb.append("…\n")
                sb.append(lines[i]).append('\n')
                last = i
                if (sb.length > 8000) break
            }
            return buildJsonObject {
                put("name", name); put("total_chars", text.length)
                put("matches", if (sb.isEmpty()) "未找到含这些词的内容" else sb.toString())
            }
        }
        val off = ((arguments["offset"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0).coerceIn(0, text.length)
        val end = minOf(text.length, off + 12_000)
        return buildJsonObject {
            put("name", name); put("total_chars", text.length); put("offset", off)
            put("content", text.substring(off, end))
            if (end < text.length) put("next_offset", end)
        }
    }
}

class SpecSaveTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "spec.save", version = 1, name = "存规范卡",
        description = "把一份说明存成规范卡（同名会覆盖）。内容来源二选一：text（直接给文字，只适合短的）或 from（编程工作区中的文件路径，比如用户分享到收集箱的说明文档：先 ws.import / inbox.read 拿到文字，或直接用 files/inbox/xxx.txt）。最多 " +
            SpecCards.MAX_CARDS + " 张，每张最多 " + SpecCards.MAX_CHARS + " 字。",
        inputSchema = sSchema(sProps("name" to sStr(30), "text" to sStr(20_000), "from" to sStr(120)), "name"),
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 10_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String = "存规范卡 " + (sArg(arguments, "name") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = SpecCards.file(context, sArg(arguments, "name").orEmpty())
        val inline = sArg(arguments, "text")
        val from = sArg(arguments, "from")?.trim().orEmpty()
        val body = when {
            !inline.isNullOrEmpty() -> inline
            from.isNotEmpty() -> {
                val src = CodeWorkspace.resolve(context, from)
                if (!src.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "工作区里没有 $from")
                if (src.length() > 3_000_000) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "这个文件过大，不适合做规范卡")
                src.readText()
            }
            else -> throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "要给 text 或 from")
        }
        if (body.isBlank()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "内容是空的")
        SpecCards.refresh(context)
        if (!f.exists() && SpecCards.names.size >= SpecCards.MAX_CARDS) throw ToolException(ErrorCodes.EXECUTION_FAILED, "规范卡过多（最多 ${SpecCards.MAX_CARDS} 张）")
        val cut = body.length > SpecCards.MAX_CHARS
        f.writeText(body.take(SpecCards.MAX_CHARS))
        SpecCards.refresh(context)
        return buildJsonObject {
            put("ok", true); put("name", f.name.removeSuffix(".txt")); put("chars", minOf(body.length, SpecCards.MAX_CHARS))
            if (cut) put("note", "内容超过上限，已截断")
        }
    }
}

class SpecDeleteTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "spec.delete", version = 1, name = "删规范卡",
        description = "删除一张规范卡。只在用户明说要删时用。",
        inputSchema = sSchema(sProps("name" to sStr(30)), "name"),
        risk = RiskLevel.MEDIUM, requiredCapabilities = emptySet(),
        approval = ApprovalMode.ALWAYS, timeoutMs = 5_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String = "删除规范卡 " + (sArg(arguments, "name") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = SpecCards.file(context, sArg(arguments, "name").orEmpty())
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这张规范卡")
        f.delete()
        SpecCards.refresh(context)
        return buildJsonObject { put("ok", true) }
    }
}
