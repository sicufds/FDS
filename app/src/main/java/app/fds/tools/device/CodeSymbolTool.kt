package app.fds.tools.device

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.File

/**
 * 1.9.57：大项目里弱模型最常见的错是找错文件、编造不存在的函数。
 * code.symbol 直接给出一个名字「真正定义在哪」和「谁在用它」，不用自己拼正则。
 */
object SymbolIndex {
    data class Hit(val file: String, val line: Int, val text: String)

    private val CODE_EXT = setOf("kt", "kts", "java", "py", "js", "ts")
    private val SKIP_DIRS = setOf("build", ".git", ".gradle", "node_modules", "__pycache__")

    fun defRegex(name: String) = Regex(
        "\\b(class|interface|object|fun|val|var|typealias|def)\\s+(<[^>]*>\\s*)?([\\w.]+\\.)?" + Regex.escape(name) + "\\b"
    )

    fun refRegex(name: String) = Regex("\\b" + Regex.escape(name) + "\\b")

    /** files: (相对路径, 内容)。返回 (定义, 引用)。 */
    fun find(files: Sequence<Pair<String, String>>, name: String, maxRefs: Int = 40): Pair<List<Hit>, List<Hit>> {
        val d = defRegex(name)
        val r = refRegex(name)
        val defs = ArrayList<Hit>()
        val refs = ArrayList<Hit>()
        for ((path, text) in files) {
            text.lineSequence().forEachIndexed { i, l ->
                if (!l.contains(name)) return@forEachIndexed
                val t = l.trim().take(160)
                when {
                    d.containsMatchIn(l) -> if (defs.size < 20) defs.add(Hit(path, i + 1, t))
                    r.containsMatchIn(l) -> if (refs.size < maxRefs) refs.add(Hit(path, i + 1, t))
                }
            }
        }
        return defs to refs
    }

    fun walk(root: File, base: File): Sequence<Pair<String, String>> =
        root.walkTopDown()
            .onEnter { it.name !in SKIP_DIRS }
            .filter { it.isFile && it.extension.lowercase() in CODE_EXT && it.length() < 400_000 }
            .map { it.relativeTo(base).path to (try { it.readText() } catch (e: Exception) { "" }) }
}

class CodeSymbolTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "code.symbol", version = 1, name = "找定义和调用",
        description = "在工作区代码里找一个名字（类、函数、变量）真正定义在哪个文件哪一行，以及哪些地方在用它。改大项目前先用它确认，别凭印象写函数名和参数。path 可限定范围（如 repos/fds-android）。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("name", buildJsonObject { put("type", "string"); put("maxLength", 120) })
                put("path", buildJsonObject { put("type", "string"); put("maxLength", 240) })
            })
            put("required", buildJsonArray { add(JsonPrimitive("name")) })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 20_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "找 " + ((arguments["name"] as? JsonPrimitive)?.contentOrNull ?: "") + " 的定义和调用"

    override fun execute(arguments: JsonObject): JsonObject {
        val name = (arguments["name"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
        if (!Regex("[\\w.]{2,120}").matches(name)) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "name 只写一个名字，比如 AgentLoop 或 runTask")
        val short = name.substringAfterLast('.')
        val base = CodeWorkspace.root(context)
        val p = (arguments["path"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
        val root = if (p.isEmpty()) base else CodeWorkspace.resolve(context, p)
        if (!root.exists()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "工作区里没有 $p")
        val (defs, refs) = SymbolIndex.find(SymbolIndex.walk(root, base), short)
        return buildJsonObject {
            put("definitions", buildJsonArray { defs.forEach { add(JsonPrimitive(it.file + ":" + it.line + ": " + it.text)) } })
            put("used_at", buildJsonArray { refs.forEach { add(JsonPrimitive(it.file + ":" + it.line + ": " + it.text)) } })
            if (defs.isEmpty()) put("note", "没找到定义：可能名字写错了，或者它来自外部库。不要假设它存在。")
        }
    }
}
