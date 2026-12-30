package app.fds.tools.files

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import androidx.core.content.FileProvider
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 文件权限的唯一入口。三档：关闭 / 部分文件夹 / 所有文件。
 * 护栏：只碰手机共享存储（/sdcard），不碰别的应用的数据；删除只是移进 FDS 回收站（30 天内可恢复）。
 */
object FsGuard {
    private const val MAX_COPY_BYTES = 300L * 1024 * 1024

    fun prefs(context: Context) = context.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    fun mode(context: Context): String = prefs(context).getString("files_mode", "off") ?: "off"

    fun folders(context: Context): Set<String> {
        val prefs = prefs(context)
        return PhonePaths.allowed(prefs.getStringSet("files_dirs", setOf("Download")).orEmpty(),
            PhonePaths.directories(root()), prefs.getBoolean("files_dirs_exact", false))
    }

    fun hasAllFilesPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else true

    fun root(): File = Environment.getExternalStorageDirectory()

    fun recycleDir(context: Context): File = File(context.applicationContext.filesDir, "recycle").also { it.mkdirs() }

    fun recycleCount(context: Context): Int = app.fds.Recycle.list(recycleDir(context)).size

    fun requireOn(context: Context) {
        if (mode(context) !in setOf("folders", "all")) throw ToolException(ErrorCodes.EXECUTION_FAILED, "用户未打开「文件管理」权限")
        if (!hasAllFilesPermission()) throw ToolException(ErrorCodes.EXECUTION_FAILED, "尚未授予「所有文件访问」，请让用户在工具页的文件管理里授予")
    }

    /** 把 AI 给的路径（相对 /sdcard 或绝对）变成真实文件，并检查在允许范围内。 */
    /** 严格解析：写、移动、删除都用它。路径不存在就是不存在，绝不“猜”到形似的别的文件上。 */
    fun resolve(context: Context, path: String?): File = resolve(context, path, false, false)

    /**
     * 1.9.194：只读（读、列、搜、导入、复制的来源）才允许宽松匹配（忽略首尾空格、大小写）。
     * 1.9.193 把宽松匹配放在所有工具上：删一个已经不存在的路径时，会删到旁边只差一个空格的那个文件夹——已经出过事。
     */
    fun resolveRead(context: Context, path: String?): File = resolve(context, path, false, true)

    // 只有过滤子项的列表和搜索可以请求根目录，不能把根交给复制、压缩等普通工具。
    internal fun listingRoot(context: Context, path: String): File = resolve(context, path, true, true)

    private fun resolve(context: Context, path: String?, allowRoot: Boolean, loose: Boolean): File {
        requireOn(context)
        val mode = mode(context)
        if (path.isNullOrBlank()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少路径")
        // A trusted relay may never borrow the global all-files scope or fuzzy path lookup.
        app.fds.core.execution.ScopedResourceContext.relayFolders()?.let { snapshot ->
            return try {
                PhonePaths.resolve(root(), path, "folders", snapshot.intersect(folders(context)))
            } catch (_: Exception) {
                throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "文件路径不在本次白名单内")
            }
        }
        val allowed = if (mode == "folders") folders(context) else emptySet()
        val f = try {
            PhonePaths.resolve(root(), path, mode, allowed, allowRoot)
        } catch (e: Exception) {
            null
        }
        if (f != null && f.exists()) return f
        if (!loose) {
            if (f != null) return f
            return try { PhonePaths.resolve(root(), path, mode, allowed, allowRoot) } catch (e: Exception) {
                throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, e.message ?: "路径无法核验")
            }
        }
        // 1.9.192：名字前后多一个空格、大小写不同（如文件夹叫「 MyDocuments」）就找不到。
        // 没找到时按「去掉首尾空格、不分大小写」逐级再找一遍；只有唯一匹配才用，用的仍然走同样的范围检查。
        val loose = looseFix(root(), path)
        if (loose != null) try {
            val g = PhonePaths.resolve(root(), loose, mode, allowed, allowRoot)
            if (g.exists()) return g
        } catch (e: Exception) { }
        // 1.9.193：要新建的文件：它的上级文件夹如果不存在，但有一个只差空格/大小写的已有文件夹，就存进那个，
        // 不再新建一个几乎同名的（上次微调包就被存进了另一个 MyDocuments）。从最深的上级往上找。
        run {
            val parts = path.trim().trimEnd('/').split('/')
            for (cut in parts.size - 1 downTo 1) {
                val parent = parts.take(cut).joinToString("/")
                if (parent.isBlank()) continue
                val exact = try { PhonePaths.resolve(root(), parent, mode, allowed, true) } catch (e: Exception) { null }
                if (exact != null && exact.exists()) break
                val lp = looseFix(root(), parent) ?: continue
                val g = try { PhonePaths.resolve(root(), lp + "/" + parts.drop(cut).joinToString("/"), mode, allowed, allowRoot) } catch (e: Exception) { null }
                if (g != null) return g
            }
        }
        if (f != null) return f
        return try {
            PhonePaths.resolve(root(), path, mode, allowed, allowRoot)
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, e.message ?: "路径无法核验")
        }
    }

    /** 逐级宽松匹配（去掉首尾空格、不分大小写）。唯一匹配时返回相对存储根的真实路径，否则 null。 */
    internal fun looseFix(root: File, path: String): String? {
        val rp = root.path.trimEnd('/')
        var rel = path.trim()
        for (pre in listOf(rp, "/storage/emulated/0", "/sdcard")) if (rel.startsWith(pre)) { rel = rel.removePrefix(pre); break }
        val segs = rel.split('/').filter { it.isNotBlank() }
        if (segs.isEmpty() || segs.any { it.trim() == ".." }) return null
        // 每一级都把「名字一样」和「去空格、不分大小写后一样」的都试一遍（回溯），整条路径只有唯一一个全对的才用
        val found = ArrayList<String>()
        fun walk(dir: File, i: Int, acc: List<String>) {
            if (found.size > 1) return
            if (i == segs.size) { found.add(acc.joinToString("/")); return }
            val key = segs[i].trim().lowercase()
            val kids = dir.listFiles() ?: return
            for (k in kids.filter { it.name == segs[i] || it.name.trim().lowercase() == key }.distinctBy { it.name }.take(4))
                walk(k, i + 1, acc + k.name)
        }
        walk(root, 0, emptyList())
        return found.singleOrNull()
    }

    /** 把文件夹放进它自己里面：改名会失败，接着的「复制再删除」会连同刚复制的一起删掉。 */
    fun requireOutside(src: File, dst: File) {
        if (dst.toPath().startsWith(src.toPath())) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "不能将文件夹移入其自身")
    }

    fun requireNotRoot(f: File) {
        if (f.path == root().canonicalPath) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "不能对存储根目录做这个操作")
        val top = f.path.removePrefix(root().canonicalPath).trimStart('/').substringBefore('/')
        if (f.path.removePrefix(root().canonicalPath).trimStart('/') == top) {
            // 直接对顶层文件夹本身（如 Download、DCIM）动手
            if (f.isDirectory) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "不能整个移动或删除顶层文件夹，请针对里面的文件")
        }
    }

    fun size(f: File): Long = if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun checkSize(f: File) {
        if (size(f) > MAX_COPY_BYTES) throw ToolException(ErrorCodes.EXECUTION_FAILED, "文件过大（超过 300MB），请由用户自行处理")
    }
}

private fun schema(props: JsonObject, required: List<String>): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", props)
    put("required", buildJsonArray { for (r in required) add(r) })
    put("additionalProperties", false)
}

private fun str(max: Int): JsonObject = buildJsonObject { put("type", "string"); put("maxLength", max) }
/** 授权弹窗里给用户看的一段内容：太长就截断并写明总字数。 */
internal fun excerpt(s: String, max: Int = 200): String = "「" + s.replace('\n', ' ').take(max) + "」" + if (s.length > max) "…共 ${s.length} 字" else ""

private fun arg(a: JsonObject, k: String): String? = (a[k] as? JsonPrimitive)?.contentOrNull

private fun d(id: String, name: String, desc: String, schema: JsonObject, ask: Boolean, risk: RiskLevel, ro: Boolean) =
    ToolDescriptor(
        id = id, version = 1, name = name, description = desc, inputSchema = schema,
        risk = risk, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = if (ask) ApprovalMode.ALWAYS else ApprovalMode.NEVER,
        timeoutMs = 60_000, readOnly = ro
    )

/**
 * 同一个文件夹里内容完全相同的文件：文件 → 和哪个相同（取名字最短的那个）。
 * 只比大小相同的，一般没有几个；要读的总量超过 [cap] 就不比了，免得列一次大文件夹等很久。
 */
internal fun sameContent(files: List<File>, cap: Long = 64L * 1024 * 1024): Map<File, String> {
    val out = HashMap<File, String>(); var left = cap
    for (g in files.filter { it.length() > 0 }.groupBy { it.length() }.values.filter { it.size > 1 }.sortedBy { it[0].length() }) {
        left -= g.sumOf { it.length() }
        if (left < 0) break
        for (s in g.groupBy { try { fileSha256(it) } catch (_: java.io.IOException) { it.path } }.values.filter { it.size > 1 }) {
            val first = s.minWith(compareBy({ it.name.length }, { it.name }))
            for (f in s) if (f != first) out[f] = first.name
        }
    }
    return out
}

internal fun fileSha256(f: File): String {
    val md = java.security.MessageDigest.getInstance("SHA-256"); val buf = ByteArray(1 shl 16)
    f.inputStream().use { s -> while (true) { val n = s.read(buf); if (n < 0) break; if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException(); md.update(buf, 0, n) } }
    return md.digest().joinToString("") { "%02x".format(it) }
}

/** fs.hash */
class FsHashTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.hash", "计算文件校验值",
        "算出手机里一个文件的 SHA-256。用来判断两个文件内容是否完全相同，或核对下载的文件是否完整。",
        schema(buildJsonObject { put("path", str(300)) }, listOf("path")), false, RiskLevel.LOW, true
    )

    override fun describeAction(arguments: JsonObject) = "计算校验值：" + (arg(arguments, "path") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = FsGuard.resolveRead(context, arg(arguments, "path"))
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "文件不存在，或者这是文件夹")
        if (f.length() > 4L * 1024 * 1024 * 1024) throw ToolException(ErrorCodes.EXECUTION_FAILED, "文件超过 4 GB，不计算")
        return buildJsonObject { put("name", f.name); put("bytes", f.length()); put("sha256", fileSha256(f)) }
    }
}

/** fs.list */
class FsListTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.list", "查看文件夹",
        "列出手机存储里某个文件夹的内容。path 相对存储根目录，例如 Download；传 / 表示根目录。一次最多 200 项；没列全时会带 total，用 offset 接着列。内容完全相同的文件会带 same_as（和哪个相同）。",
        schema(buildJsonObject { put("path", str(300)); put("offset", buildJsonObject { put("type", "integer") }) }, listOf("path")), false, RiskLevel.LOW, true
    )

    override fun describeAction(arguments: JsonObject) = "查看文件夹：" + (arg(arguments, "path") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = FsGuard.listingRoot(context, arg(arguments, "path").orEmpty().ifEmpty { "/" })
        if (!f.isDirectory) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "不是文件夹或不存在")
        val root = f == FsGuard.root().canonicalFile
        val allowed = if (root && FsGuard.mode(context) == "folders") FsGuard.folders(context) else null
        val all = f.listFiles().orEmpty().filter {
            (if (root) PhonePaths.top(it.name) else PhonePaths.visible(it.name)) &&
                (allowed == null || it.name in allowed) && !java.nio.file.Files.isSymbolicLink(it.toPath())
        }.sortedBy { it.name }
        val from = (arg(arguments, "offset")?.toIntOrNull() ?: 0).coerceIn(0, all.size)
        val visible = all.drop(from).take(200)
        val same = sameContent(all.filter { it.isFile })
        return buildJsonObject {
            if (visible.size < all.size) put("total", all.size)
            put("items", buildJsonArray {
                for (k in visible) add(buildJsonObject {
                    put("name", k.name)
                    put("dir", k.isDirectory)
                    if (k.isFile) put("bytes", k.length())
                    same[k]?.let { put("same_as", it) }
                })
            })
        }
    }
}

/** fs.read */
class FsReadTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.read", "读取文件内容",
        "读取一个文字文件的前 4000 字（txt、md、csv、json、日志等）。每次都会先问用户。",
        schema(buildJsonObject { put("path", str(300)) }, listOf("path")), true, RiskLevel.MEDIUM, true
    )

    override fun describeAction(arguments: JsonObject) = "读取文件：" + (arg(arguments, "path") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = FsGuard.resolveRead(context, arg(arguments, "path"))
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "文件不存在")
        if (f.length() > 5_000_000) throw ToolException(ErrorCodes.EXECUTION_FAILED, "文件过大，不读")
        val head = f.inputStream().use { it.readNBytes0(16000) }
        if (head.take(512).count { it.toInt() == 0 } > 0) throw ToolException(ErrorCodes.EXECUTION_FAILED, "这不是文字文件")
        return buildJsonObject { put("text", DocText.decode(head).take(4000)); put("bytes", f.length()) }
    }

    private fun java.io.InputStream.readNBytes0(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (out.size() < max) { val n = read(buf); if (n < 0) break; out.write(buf, 0, n) }
        return out.toByteArray()
    }
}

/** 1.8.19：不让 AI 用 fs.write 写“假的”图片/压缩包（只是字的占位文件）。 */
internal object FsWriteRules {
    private val BIN = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "zip", "rwmod", "apk", "7z", "rar", "pdf", "xlsx", "docx", "pptx", "mp3", "mp4", "gguf", "so", "jar")
    fun isBinary(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in BIN
}

/** fs.write */
class FsWriteTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.write", "写入文件",
        "把文字写进手机存储中的文件（已有文件须为 1 MiB 内 UTF-8 文本，覆盖前自动备份，可用 undo 撤回）。path 相对存储根目录，如 Documents/清单.txt。",
        schema(buildJsonObject { put("path", str(300)); put("content", str(50000)) }, listOf("path", "content")),
        true, RiskLevel.MEDIUM, false
    )

    override fun describeAction(arguments: JsonObject): String {
        val old = try { FsGuard.resolve(context, arg(arguments, "path")).takeIf { it.isFile }?.length() } catch (_: Exception) { null }
        val text = arg(arguments, "content").orEmpty()
        return (if (old == null) "新建文件：" else "覆盖文件：") + (arg(arguments, "path") ?: "") + "（" + (if (old == null) "" else "原来 $old 字节，") + "写入 ${text.length} 字：" + excerpt(text) + "）"
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val f = FsGuard.resolve(context, arg(arguments, "path"))
        FsGuard.requireNotRoot(f)
        if (f.isDirectory) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "这是文件夹")
        if (FsWriteRules.isBinary(f.name)) throw ToolException(ErrorCodes.INVALID_ARGUMENTS,
            "fs.write 只能写文字文件。图片、压缩包、模组包这类要先在工作区 files/ 里做好，再用 ws.export 存到手机；不要写占位文件冒充。")
        val content = arg(arguments, "content") ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少文字")
        val note = try {
            if (f.exists()) {
                if (runCatching { app.fds.core.kernel.fs.PhoneSwap.read(f).contentEquals(content.encodeToByteArray()) }.getOrDefault(false))
                    return buildJsonObject { put("written", f.name); put("note", "内容和原来一样，未改动") }
                app.fds.core.kernel.fs.PhoneDirect.modelReplace(context, f.path, "fs.write") { content }
            } else {
                app.fds.UndoLog.createPhone(context, f, content)
            }
        } catch (e: app.fds.core.kernel.fs.PhoneDirect.Untouched) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, e.message ?: "文件未改动")
        } catch (_: IllegalArgumentException) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "文件未改动：只能覆盖 1 MiB 以内的 UTF-8 文字文件，新内容也要在 1 MiB 以内")
        } catch (_: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "写入未确认成功，请核对文件与操作记录，勿自动重试")
        }
        return buildJsonObject { put("written", f.name); put("note", note) }
    }
}

/** 返回它在回收站里的位置。 */
internal fun moveToRecycle(context: Context, f: File, copyOnly: Boolean = false): File {
    FsGuard.checkSize(f)
    val data = context.applicationContext.filesDir.canonicalPath + "/"; val at = f.canonicalPath
    val rel = if (at.startsWith(data)) "@" + at.removePrefix(data) else f.path.removePrefix(FsGuard.root().canonicalPath).trimStart('/')
    return synchronized(app.fds.update.JournalScan) {
        val dest = app.fds.RecycleBudget.destination(FsGuard.recycleDir(context), f, rel, app.fds.StorageUsage.RECYCLE_CAP)
        check(f.copyRecursively(dest, overwrite = false)) { "回收站备份失败" }
        if (!copyOnly) check(f.deleteRecursively()) { "文件未完全移入回收站，请核对" }
        dest
    }
}

/** fs.copy */
class FsCopyTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.copy", "复制文件",
        "复制文件或文件夹。from、to 都相对存储根目录；to 已存在时会拒绝。每次都会先问用户。",
        schema(buildJsonObject { put("from", str(300)); put("to", str(300)) }, listOf("from", "to")),
        true, RiskLevel.MEDIUM, false
    )

    override fun describeAction(arguments: JsonObject) = "复制：" + (arg(arguments, "from") ?: "") + " → " + (arg(arguments, "to") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val src = FsGuard.resolveRead(context, arg(arguments, "from"))
        val dst = FsGuard.resolve(context, arg(arguments, "to"))
        if (!src.exists()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "源文件不存在")
        if (dst.exists()) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, if (dst.isDirectory) "目标是已有的文件夹，请写明目标文件名" else "目标已存在，不会覆盖")
        FsGuard.requireOutside(src, dst)
        FsGuard.checkSize(src)
        dst.parentFile?.mkdirs()
        src.copyRecursively(dst, overwrite = false)
        return buildJsonObject { put("copied", dst.name) }
    }
}

/** fs.move（也用来重命名） */
class FsMoveTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.move", "移动或重命名",
        "移动文件或文件夹，也可用来重命名。from、to 都相对存储根目录；to 已存在时会拒绝。每次都会先问用户。",
        schema(buildJsonObject { put("from", str(300)); put("to", str(300)) }, listOf("from", "to")),
        true, RiskLevel.MEDIUM, false
    )

    override fun describeAction(arguments: JsonObject) = "移动：" + (arg(arguments, "from") ?: "") + " → " + (arg(arguments, "to") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val src = FsGuard.resolve(context, arg(arguments, "from"))
        val dst = FsGuard.resolve(context, arg(arguments, "to"))
        FsGuard.requireNotRoot(src)
        if (!src.exists()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "源文件不存在")
        if (dst.exists()) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, if (dst.isDirectory) "目标是已有的文件夹，请写明目标文件名" else "目标已存在，不会覆盖")
        FsGuard.requireOutside(src, dst)
        app.fds.UndoLog.recordMove(context, src, dst) {
            dst.parentFile?.mkdirs()
            if (!src.renameTo(dst)) {
                FsGuard.checkSize(src)
                app.fds.core.kernel.fs.FsTx.moveSafely(src, dst)
            }
        }
        return buildJsonObject { put("moved", dst.name) }
    }
}

/** fs.delete：移进回收站，不是真删。 */
class FsDeleteTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.delete", "删除文件（进回收站）",
        "删除文件或文件夹：实际是移进 FDS 回收站，30 天内可用 fs.restore 恢复。每次都会先问用户。",
        schema(buildJsonObject { put("path", str(300)) }, listOf("path")), true, RiskLevel.HIGH, false
    )

    override fun describeAction(arguments: JsonObject) = "删除（进回收站）：" + (arg(arguments, "path") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val f = FsGuard.resolve(context, arg(arguments, "path"))
        FsGuard.requireNotRoot(f)
        if (!f.exists()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "不存在")
        val bin = moveToRecycle(context, f)
        try { app.fds.UndoLog.recordDelete(context, f, bin) } catch (_: Exception) { }
        return buildJsonObject { put("moved_to_recycle", f.name); put("note", "30 天内可恢复") }
    }
}

/** fs.restore：从回收站恢复；不传 name 则列出回收站。 */
class FsRestoreTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.restore", "回收站恢复",
        "不传 name：列出回收站中的项目；传 name：把它恢复到原位置（原位置已有同名文件则拒绝）。",
        schema(buildJsonObject { put("name", str(300)) }, emptyList()), true, RiskLevel.MEDIUM, false
    )

    override fun describeAction(arguments: JsonObject) = "回收站：" + (arg(arguments, "name") ?: "查看")

    override fun execute(arguments: JsonObject): JsonObject {
        FsGuard.requireOn(context)
        val dir = FsGuard.recycleDir(context)
        val name = arg(arguments, "name")
        val all = dir.listFiles()?.sortedBy { it.name } ?: emptyList()
        if (name.isNullOrBlank()) {
            return buildJsonObject {
                // 1.9.194：同时给出原位置，恢复时写原位置或文件名都行
                put("items", buildJsonArray { for (k in all) add(buildJsonObject { put("name", k.name); put("from", RecycleNames.original(k.name)) }) })
            }
        }
        // 1.9.194：以前只认回收站里的内部名（时间戳__路径），AI 写原路径或文件名都找不到，删错了救不回来
        val item = RecycleNames.pick(all.map { it.name }, name)?.let { File(dir, it) }
            ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "回收站里没有这一项（不传 name 可以列出回收站中的东西和它们的原位置）")
        if (!item.canonicalPath.startsWith(dir.canonicalPath + "/") || !item.exists()) {
            throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "回收站里没有这一项")
        }
        if (app.fds.Recycle.inside(item.name) != null) return buildJsonObject {
            put("restored", app.fds.Recycle.restore(app.fds.Recycle.list(dir).first { it.file.name == item.name }, FsGuard.root(), File(context.applicationContext.filesDir, "userfiles"))) }
        val rel = RecycleNames.original(item.name)
        val target = FsGuard.resolve(context, rel)
        if (target.exists()) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "原位置已有同名文件")
        target.parentFile?.mkdirs()
        item.copyRecursively(target, overwrite = false)
        item.deleteRecursively()
        return buildJsonObject { put("restored", rel) }
    }
}

/** fs.share：打开系统分享面板并附上文件，由用户选发到哪里、按发送。 */
class FsShareTool(private val context: Context) : Tool {
    override val descriptor = d(
        "fs.share", "分享文件",
        "打开系统分享面板并附上这个文件（比如把更新包发到网盘）。几个一起分享时不写 path，写 paths 清单。AI 不会自动发出，由用户自己选目标并按发送。",
        schema(buildJsonObject { put("path", str(300)); put("paths", buildJsonObject { put("type", "array"); put("maxItems", 50); put("items", str(300)) }) }, emptyList()), false, RiskLevel.LOW, false
    )

    override fun describeAction(arguments: JsonObject) = "分享文件：" + paths(arguments).joinToString("、")

    private fun paths(a: JsonObject) = listOfNotNull(arg(a, "path")) + (a["paths"] as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    override fun execute(arguments: JsonObject): JsonObject {
        val files = paths(arguments).map { FsGuard.resolve(context, it) }
        if (files.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "缺少路径")
        files.firstOrNull { !it.isFile }?.let { throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "文件不存在，或者这是文件夹：${it.name}") }
        val app = context.applicationContext
        val uris = try {
            files.map { FileProvider.getUriForFile(app, app.packageName + ".fileprovider", it) }
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "无法生成分享链接")
        }
        // 类型写准，能接收的应用才会出现；几种混在一起就写成通用的
        val types = files.map { android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.extension.lowercase()) ?: "*/*" }.toSet()
        val send = Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
            type = types.singleOrNull() ?: "*/*"
            if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            clipData = android.content.ClipData.newRawUri(null, uris[0]).also { c -> uris.drop(1).forEach { c.addItem(android.content.ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "分享").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            app.startActivity(chooser)
        } catch (e: ActivityNotFoundException) {
            throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有能接收文件的应用")
        }
        return buildJsonObject { put("opened", true); put("note", "需由用户选择目标并点击发送") }
    }
}

/** 1.9.194：回收站里的名字是「时间戳__原路径（/ 换成 ｜）」。按内部名、原路径或文件名都能找到。 */
object RecycleNames {
    fun original(item: String): String = item.substringAfter("__").replace('｜', '/')
    private fun norm(p: String) = p.trim().removePrefix("手机:").trim('/').replace(Regex("/+"), "/")

    /** 找不到返回 null；同一个原位置删过好几次就取最新的；只给文件名且有多个不同原位置时不猜。 */
    fun pick(items: List<String>, query: String): String? {
        if (query in items) return query
        val q = norm(query)
        if (q.isEmpty()) return null
        val exact = items.filter { norm(original(it)) == q }
        if (exact.isNotEmpty()) return exact.maxByOrNull { it.substringBefore("__").toLongOrNull() ?: 0L }
        val loose = items.filter { norm(original(it)).trim().equals(q.trim(), ignoreCase = true) ||
            norm(original(it)).split('/').map { s -> s.trim() } == q.split('/').map { s -> s.trim() } }
        if (loose.isNotEmpty()) return loose.maxByOrNull { it.substringBefore("__").toLongOrNull() ?: 0L }
        val byName = items.filter { norm(original(it)).substringAfterLast('/').trim() == q.substringAfterLast('/').trim() }
        return if (byName.map { norm(original(it)) }.distinct().size == 1) byName.maxByOrNull { it.substringBefore("__").toLongOrNull() ?: 0L } else null
    }
}
