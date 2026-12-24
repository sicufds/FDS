package app.fds.tools.files

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.core.runtime.DirectoryBoundary
import app.fds.tools.device.CodeWorkspace
import java.util.zip.ZipFile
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
 * 1.9.5 文件/模组：看工作区里的压缩包（zip、rwmod、jar、apk…）不用再一次次写脚本、点批准。
 * 只读，只看 FDS 工作区里的文件，所以不弹窗。
 */
object ZipPeek {
    private val TEXT = setOf("ini", "txt", "md", "json", "xml", "cfg", "template", "csv", "yml", "yaml", "properties", "lua", "js", "py", "html", "tmx")

    fun isText(name: String) = name.substringAfterLast('.', "").lowercase() in TEXT || !name.substringAfterLast('/').contains('.')

    /** PNG 文件头里的宽高；不是 PNG 返回 null。 */
    fun pngSize(head: ByteArray): Pair<Int, Int>? {
        if (head.size < 24 || head[0] != 0x89.toByte() || head[1] != 'P'.code.toByte()) return null
        fun i(o: Int) = ((head[o].toInt() and 255) shl 24) or ((head[o + 1].toInt() and 255) shl 16) or ((head[o + 2].toInt() and 255) shl 8) or (head[o + 3].toInt() and 255)
        return i(16) to i(20)
    }

    /** 按文件夹统计：前 depth 层目录 → 文件数，以及按扩展名统计。 */
    fun overview(names: List<String>, depth: Int): Pair<List<Pair<String, Int>>, List<Pair<String, Int>>> {
        val dirs = HashMap<String, Int>(); val exts = HashMap<String, Int>()
        for (n in names) {
            val parts = n.split('/')
            val d = if (parts.size <= 1) "（根目录）" else parts.dropLast(1).take(depth).joinToString("/")
            dirs[d] = (dirs[d] ?: 0) + 1
            val e = n.substringAfterLast('/').substringAfterLast('.', "（无扩展名）").lowercase()
            exts[e] = (exts[e] ?: 0) + 1
        }
        return dirs.entries.sortedByDescending { it.value }.map { it.key to it.value } to exts.entries.sortedByDescending { it.value }.map { it.key to it.value }
    }
}

class ZipPeekTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "ws.zip", version = 1, name = "看压缩包",
        description = "看工作区里的压缩包（zip、rwmod 模组包、jar、apk），不用写脚本、不弹窗。探索模组先用它，别一点点写脚本去看。" +
            "action：overview（目录结构和文件类型统计，depth 看几层）、list（列文件，filter 按名字里的文字筛，png 会带宽高）、" +
            "read（读包里一个文字文件，entry 写包内路径，长文件用 offset 接着读）、grep（在包里所有文字文件里搜 pattern，返回 文件:行号: 那一行）、" +
            "extract（解出来给代码用：entry 解一个文件，或 filter 解出路径里含这段文字的一批，最多 400 个；放到 files/unz/包名/ 下，保留包里的文件夹；不用自己写解压脚本）。" +
            "path 写工作区路径，如 files/inbox/xxx.rwmod。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("path", buildJsonObject { put("type", "string") })
                put("action", buildJsonObject { put("type", "string") })
                put("filter", buildJsonObject { put("type", "string") })
                put("entry", buildJsonObject { put("type", "string") })
                put("pattern", buildJsonObject { put("type", "string") })
                put("depth", buildJsonObject { put("type", "integer") })
                put("offset", buildJsonObject { put("type", "integer") })
                put("max", buildJsonObject { put("type", "integer") })
            })
            put("required", buildJsonArray { add("path"); add("action") })
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 60_000, readOnly = false
    )

    private fun s(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    private fun n(a: JsonObject, k: String, d: Int) = (a[k] as? JsonPrimitive)?.intOrNull ?: d

    override fun describeAction(arguments: JsonObject): String = "看压缩包 " + s(arguments, "path").substringAfterLast('/') + "（" + s(arguments, "action") + "）"

    override fun execute(arguments: JsonObject): JsonObject {
        val path = s(arguments, "path")
        val f = app.fds.tools.files.DataFiles.candidates(path).firstNotNullOfOrNull { c ->
            try { CodeWorkspace.resolve(context, c).takeIf { it.isFile } } catch (e: Exception) { null }
        } ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "工作区里没有 $path（手机里的先用 ws.import 导入）")
        val zip = try { ZipFile(f) } catch (e: Exception) { throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "这不是压缩包，或者坏了") }
        zip.use { z ->
            val all = z.entries().toList().filter { !it.isDirectory }
            val max = n(arguments, "max", 150).coerceIn(1, 400)
            return when (s(arguments, "action").lowercase()) {
                "overview", "" -> {
                    val (dirs, exts) = ZipPeek.overview(all.map { it.name }, n(arguments, "depth", 2).coerceIn(1, 6))
                    buildJsonObject {
                        put("files", all.size)
                        put("bytes", f.length())
                        put("folders", JsonArray(dirs.take(max).map { JsonPrimitive(it.second.toString() + "  " + it.first) }))
                        put("types", JsonArray(exts.take(30).map { JsonPrimitive(it.first + " ×" + it.second) }))
                        if (dirs.size > max) put("note", "文件夹太多，只给了前 $max 个；用 list + filter 看具体的")
                    }
                }
                "list" -> {
                    val filter = s(arguments, "filter").lowercase()
                    val sel = all.filter { filter.isEmpty() || it.name.lowercase().contains(filter) }
                    buildJsonObject {
                        put("matched", sel.size)
                        put("entries", JsonArray(sel.take(max).map { e ->
                            val dim = if (e.name.lowercase().endsWith(".png")) try {
                                z.getInputStream(e).use { ins -> val b = ByteArray(24); var r = 0; while (r < 24) { val k = ins.read(b, r, 24 - r); if (k <= 0) break; r += k }; ZipPeek.pngSize(b) }?.let { " " + it.first + "×" + it.second } ?: ""
                            } catch (x: Exception) { "" } else ""
                            JsonPrimitive(e.name + "  " + e.size + "B" + dim)
                        }))
                        if (sel.size > max) put("note", "只给了前 $max 个，用 filter 缩小范围")
                    }
                }
                "read" -> {
                    val name = s(arguments, "entry").trimStart('/')
                    val e = z.getEntry(name) ?: all.firstOrNull { it.name.equals(name, true) }
                        ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "包里没有 $name（先用 list 看准确路径）")
                    val text = z.getInputStream(e).use { it.readBytes() }.toString(Charsets.UTF_8)
                    app.fds.tools.device.Paging.page(text, n(arguments, "offset", 0), 6000)
                }
                "grep" -> {
                    val p = s(arguments, "pattern")
                    if (p.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "grep 要给 pattern")
                    val re = app.fds.tools.device.CodeSearch.regexOf(p, true)
                    val filter = s(arguments, "filter").lowercase()
                    val hits = ArrayList<String>()
                    for (e in all) {
                        if (hits.size >= max) break
                        if (!ZipPeek.isText(e.name) || e.size > 1_000_000) continue
                        if (filter.isNotEmpty() && !e.name.lowercase().contains(filter)) continue
                        val text = try { z.getInputStream(e).use { it.readBytes() }.toString(Charsets.UTF_8) } catch (x: Exception) { continue }
                        for ((ln, line) in app.fds.tools.device.CodeSearch.matches(text, re, max - hits.size)) hits.add(e.name + ":" + ln + ": " + line)
                    }
                    buildJsonObject { put("count", hits.size); put("hits", JsonArray(hits.map { JsonPrimitive(it) })) }
                }
                "extract" -> {
                    // 1.9.46：AI 以前总是自己写 zipfile 脚本解压，每次多两三步还容易出错
                    val name = s(arguments, "entry").trimStart('/')
                    val filter = s(arguments, "filter").lowercase()
                    if (name.isEmpty() && filter.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "extract 要给 entry（一个文件）或 filter（一批）")
                    val sel = if (name.isNotEmpty()) listOfNotNull(z.getEntry(name)?.takeIf { !it.isDirectory } ?: all.firstOrNull { it.name.equals(name, true) } ?: all.singleOrNull { it.name.endsWith("/" + name) })
                        else all.filter { it.name.lowercase().contains(filter) }
                    if (sel.isEmpty()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "包里没有对得上的文件（先用 list 看准确路径）")
                    if (sel.size > 400) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "对得上 ${sel.size} 个，太多了；filter 写得更具体一点（最多 400 个）")
                    if (sel.sumOf { it.size.coerceAtLeast(0) } > 60_000_000) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "加起来超过 60MB，分几批解")
                    val workspace = CodeWorkspace.root(context)
                    val folder = f.nameWithoutExtension.replace(Regex("[^\\w\\u4e00-\\u9fff.-]"), "_")
                    val base = java.io.File(workspace, "files/unz/$folder")
                    val out = ArrayList<String>()
                    for (e in sel) {
                        val t = DirectoryBoundary.extractionFile(workspace, folder, e.name) ?: continue
                        t.parentFile?.mkdirs()
                        z.getInputStream(e).use { ins -> t.outputStream().use { ins.copyTo(it) } }
                        out.add(CodeWorkspace.rel(context, t))
                    }
                    buildJsonObject {
                        put("extracted", out.size)
                        put("dir", CodeWorkspace.rel(context, base))
                        put("files", JsonArray(out.take(30).map { JsonPrimitive(it) }))
                        if (out.size > 30) put("note", "只列了前 30 个，全部在 dir 里")
                    }
                }
                else -> throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "action 只能是 overview / list / read / grep / extract")
            }
        }
    }
}
