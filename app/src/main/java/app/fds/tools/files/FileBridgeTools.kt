package app.fds.tools.files

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.device.CodeWorkspace
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

// ---------------------------------------------------------------------------------------------
// 文件进出：手机上的文件 → 工作区 files/ 文件夹（脚本在这里处理）→ 处理好的结果 → 手机上你指定的位置。
// 两个方向每次都要你确认，并且都受“文件管理”权限和允许的文件夹限制（FsGuard）。AI 碰不到别的文件。
// ---------------------------------------------------------------------------------------------

internal object DataFiles {
    const val MAX_FILE = 300L * 1024 * 1024
    const val MAX_TOTAL = 1024L * 1024 * 1024

    /** 1.8.19：AI 给的文件名常常漏掉 files/ 或 files/out/：按顺序试这几个写法。 */
    fun candidates(name: String): List<String> {
        val n = name.trim().replace('\\', '/').trimStart('/')
        if (n.isEmpty()) return emptyList()
        // 写了文件夹就只认这个位置：以前会退回去按文件名找，可能拿到另一个文件夹里的同名旧稿
        return if (n.startsWith("files/")) listOf(n) else listOf(n, "files/$n", "files/out/$n")
    }

    /** 几个来源会写到同一个位置的，按目标分组列出来。手机存储不分大小写，A.pdf 和 a.pdf 是同一个。 */
    fun clashes(targets: List<Pair<String, String>>): Map<String, List<String>> =
        targets.groupBy({ it.second.lowercase() }, { it }).values.filter { l -> l.map { it.first }.distinct().size > 1 }
            .associate { l -> l.first().second to l.map { it.first }.distinct() }

    /** to 写成文件夹（以 / 结尾）时，补上原文件名。 */
    /** 1.8.20：to 写成文件夹时补上原文件名：以 / 结尾、是已有文件夹、或最后一段没有扩展名而源文件有，都当文件夹。 */
    fun destName(to: String, srcName: String, isDir: Boolean = false): String {
        val t = to.trim()
        val last = t.trimEnd('/').substringAfterLast('/')
        val folder = t.endsWith("/") || isDir || (!last.contains('.') && srcName.contains('.'))
        return if (folder) t.trimEnd('/') + "/" + srcName else t
    }

    fun dir(ctx: Context): File = File(CodeWorkspace.root(ctx), "files").also { it.mkdirs() }

    fun total(ctx: Context): Long = dir(ctx).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** 工作区文件名只允许字母数字下划线点横杠和中文：其它字符换成下划线。 */
    fun safeName(name: String): String {
        val n = name.trim().substringAfterLast('/').replace(Regex("""[^\w一-龥.-]"""), "_").trim('.', '_')
        return (n.ifEmpty { "file" }).takeLast(70)
    }
}

private fun fbStr(max: Int): JsonObject = buildJsonObject { put("type", "string"); put("maxLength", max) }
private fun fbArg(a: JsonObject, k: String): String? = (a[k] as? JsonPrimitive)?.contentOrNull

private fun fbSize(n: Long): String = when {
    n >= 1024L * 1024 -> String.format("%.1f MB", n / 1048576.0)
    n >= 1024 -> (n / 1024).toString() + " KB"
    else -> "$n 字节"
}

class WsImportTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "ws.import", version = 1, name = "将文件导入工作区",
        description = "把手机存储中的一个文件复制进编程工作区的 files 文件夹，供 Python 处理（Excel、PDF、图片、CSV、压缩包等都行）。" +
            "path 相对存储根目录，如 Download/报表.xlsx（不知道路径先用 fs.search 找）。返回 ws_path，如 files/报表.xlsx，Python 里直接 open 或交给 openpyxl / pypdf / PIL。" +
            "原文件不会被改动。每次都会先问用户，并显示文件名和大小。最大 300MB。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("path", fbStr(300)); put("name", fbStr(70)) })
            put("required", buildJsonArray { add("path") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER, timeoutMs = 60_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String {
        val p = fbArg(arguments, "path") ?: ""
        val size = try { FsGuard.resolveRead(context, p).takeIf { it.isFile }?.let { "（" + fbSize(it.length()) + "）" } ?: "" } catch (e: Exception) { "" }
        return "将手机中的文件 $p$size 复制到编程工作区供脚本处理。原文件不会改动。"
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val src = FsGuard.resolveRead(context, fbArg(arguments, "path"))
        if (!src.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "文件不存在，或者这是个文件夹")
        if (src.length() > DataFiles.MAX_FILE) throw ToolException(ErrorCodes.EXECUTION_FAILED, "文件超过 300MB，过大")
        if (!app.fds.Workspaces.currentIsExternal(context) && DataFiles.total(context) + src.length() > DataFiles.MAX_TOTAL) throw ToolException(ErrorCodes.EXECUTION_FAILED, "工作区中的文件已很多了（上限 1GB），请先让用户清理")
        val dir = DataFiles.dir(context)
        val dest = FileOps.uniqueIn(dir, DataFiles.safeName(fbArg(arguments, "name") ?: src.name))
        src.copyTo(dest, overwrite = false)
        return buildJsonObject {
            put("ws_path", "files/" + dest.name)
            put("bytes", dest.length())
        }
    }
}

class WsExportTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "ws.export", version = 2, name = "结果存回手机",
        description = "把工作区 files 里做好的文件复制到手机存储。这是把文件放到手机上的唯一办法（代码里写 Documents/… 只会写在工作区里）。" +
            "多个文件一次导出：names 给数组（如 [\"files/out/a.png\",\"files/out/b.rwmod\"]），to 给文件夹（如 Download/我的模组/），只问用户一次。" +
            "单个文件也可以用 name；to 写文件夹或 文件夹/新名字。同名旧文件先备份。返回每个文件在手机上的路径和 verified。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("name", fbStr(120))
                put("names", buildJsonObject { put("type", "array"); put("items", fbStr(120)); put("maxItems", 20) })
                put("to", fbStr(300))
            })
            put("required", buildJsonArray { add("to") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.ALWAYS, timeoutMs = 120_000, readOnly = false
    )

    private fun names(a: JsonObject): List<String> {
        val list = (a["names"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        val one = fbArg(a, "name")?.trim().orEmpty()
        return (list + listOfNotNull(one.takeIf { it.isNotEmpty() })).distinct().take(20)
    }

    private fun findSrc(name: String): java.io.File? {
        val hits = DataFiles.candidates(name).mapNotNull { c ->
            try { CodeWorkspace.resolve(context, c).takeIf { it.isFile } } catch (e: Exception) { null }
        }.distinctBy { it.path }
        // 只写了文件名，而几个地方都有：不替用户猜是哪一份
        if (hits.size > 1 && !name.trim().trimStart('/').contains('/')) throw ToolException(ErrorCodes.INVALID_ARGUMENTS,
            "有多个同名文件：" + hits.joinToString("、") { CodeWorkspace.rel(context, it) } + "。请写明完整路径")
        return hits.firstOrNull()
    }

    private fun shownSrc(name: String): String = try {
        findSrc(name)?.let { CodeWorkspace.rel(context, it) + "（" + fbSize(it.length()) + "）" } ?: "$name（未找到）"
    } catch (e: ToolException) { "$name（有多个同名文件，不会保存）" }

    /** 没找到时，告诉 AI 同名文件在哪里，由它写明路径再来。 */
    private fun missing(name: String): String {
        val base = name.trim().replace('\\', '/').substringAfterLast('/')
        val same = try { DataFiles.dir(context).walkTopDown().filter { it.isFile && it.name == base }.take(5).map { CodeWorkspace.rel(context, it) }.toList() } catch (e: Exception) { emptyList() }
        return "工作区中未找到（已尝试 " + DataFiles.candidates(name).joinToString("、") + "）。" +
            (if (same.isEmpty()) "" else "其他位置有同名文件：" + same.joinToString("、") + "，如需要请写明该路径。") + "用 code.ls 看 data_files 中的准确路径"
    }

    override fun describeAction(arguments: JsonObject): String {
        val to = fbArg(arguments, "to") ?: ""
        val ns = names(arguments)
        val lines = ns.joinToString("\n") { n -> "· " + shownSrc(n) }
        return "把 " + ns.size + " 个做好的文件保存到手机的 " + to + "（同名旧文件先备份）：\n" + lines
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val ns = names(arguments)
        if (ns.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "要给 name 或 names")
        val to0 = fbArg(arguments, "to").orEmpty().trim()
        if (to0.isBlank()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "to 要写手机上的文件夹，如 Download/我的模组/")
        val to = if (ns.size > 1 && !to0.endsWith("/")) "$to0/" else to0
        val toIsDir = try { FsGuard.resolve(context, to).isDirectory } catch (e: Exception) { false }
        // 写之前先看目标有没有撞在一起：以前后一个会盖掉前一个，还报两个都成功
        val plan = ns.mapNotNull { n -> (try { findSrc(n) } catch (e: ToolException) { null })?.let { n to it } }.distinctBy { it.second.path }
        val clash = DataFiles.clashes(plan.map { (_, f) -> CodeWorkspace.rel(context, f) to DataFiles.destName(to, f.name, toIsDir) })
        if (clash.isNotEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "未保存任何文件：" +
            clash.entries.joinToString("；") { it.value.joinToString("、") + " 都会存为 " + it.key } + "。请分次保存，在 to 中写明不同的文件夹或文件名")
        val again = ns.filter { n -> plan.none { it.first == n } && (try { findSrc(n) } catch (e: ToolException) { null }) != null }.toSet()
        val results = ArrayList<JsonObject>()
        val batch = app.fds.UndoLog.PhoneBatch(context, "ws.export")
        for (name in ns - again) {
            results.add(try {
                exportOne(name, to, toIsDir, batch)
            } catch (e: ToolException) {
                buildJsonObject { put("name", name); put("verified", false); put("error", e.message ?: "失败") }
            } catch (e: Exception) {
                buildJsonObject { put("name", name); put("verified", false); put("error", "写入失败：" + (e.message ?: e.javaClass.simpleName).take(120)) }
            })
        }
        val ok = results.count { (it["verified"] as? JsonPrimitive)?.contentOrNull == "true" }
        if (ok == 0) throw ToolException(ErrorCodes.EXECUTION_FAILED,
            results.joinToString("；") { ((it["name"] as? JsonPrimitive)?.contentOrNull ?: "") + "：" + ((it["error"] as? JsonPrimitive)?.contentOrNull ?: "") })
        return buildJsonObject {
            put("saved", ok)
            put("failed", results.size - ok)
            put("files", kotlinx.serialization.json.JsonArray(results))
        }
    }

    private fun exportOne(name: String, to: String, toIsDir: Boolean, batch: app.fds.UndoLog.PhoneBatch): JsonObject {
        val src = findSrc(name) ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND,
            missing(name))
        if (src.length() > DataFiles.MAX_FILE) throw ToolException(ErrorCodes.EXECUTION_FAILED, "文件超过 300MB")
        val rel = DataFiles.destName(to, src.name, toIsDir)
        val dest = FsGuard.resolve(context, rel)
        FsGuard.requireNotRoot(dest)
        if (dest.isDirectory) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "目标 $rel 是个文件夹")
        var p = dest.parentFile
        while (p != null && !p.exists()) p = p.parentFile
        if (p != null && p.isFile) throw ToolException(ErrorCodes.EXECUTION_FAILED,
            "路径中的「" + p.name + "」是文件而非文件夹，无法新建。请更换文件夹名称，或经用户允许后先删除该文件")
        dest.parentFile?.mkdirs()
        val note = batch.write(dest) { src.copyTo(dest, overwrite = true) }
        return buildJsonObject {
            put("name", src.name)
            put("phone_path", rel)
            put("note", note)
            put("bytes", dest.length())
            put("verified", dest.isFile && dest.length() == src.length())
        }
    }
}
