package app.fds.tools.files

import android.content.Context
import android.graphics.BitmapFactory
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.screen.ScreenOcr
import java.io.File
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

// ---------------------------------------------------------------------------------------------
// 收集箱：用户从别的应用“分享”过来的文件、图片、文字，都先放在这里（工作区 files/inbox/）。
// 攒够了让 AI 一次整理成表格或文档。放进来是用户主动分享的，所以 AI 读取不再逐个确认；
// 删除（移进回收站）仍要用户确认。
// ---------------------------------------------------------------------------------------------

internal object Inbox {
    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "webp", "bmp", "gif", "heic")
    private val TEXT_EXT = setOf("txt", "md", "csv", "json", "log", "xml", "html", "htm", "kt", "py", "js", "java", "yml", "yaml", "ini")

    fun dir(ctx: Context): File = File(DataFiles.dir(ctx), "inbox").also { it.mkdirs() }

    fun list(ctx: Context): List<File> = order(dir(ctx).listFiles().orEmpty().filter { it.isFile })
    /** 新放进来的在前。名字里的时间不带年份，跨年会排反，所以看文件自己的时间。 */
    internal fun order(l: List<File>) = l.sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })

    fun count(ctx: Context): Int = list(ctx).size

    fun kindOf(f: File): String {
        val e = f.extension.lowercase()
        return when {
            e in IMAGE_EXT -> "image"
            e in TEXT_EXT -> "text"
            e == "pdf" -> "pdf"
            e in setOf("xlsx", "xls") -> "excel"
            e in setOf("docx", "doc") -> "word"
            e in setOf("zip", "apk", "rar", "7z") -> "archive"
            else -> "file"
        }
    }

    /** 工作区里的路径，AI 和 Python 都用这个。 */
    fun wsPath(f: File): String = "files/inbox/" + f.name

    private fun uniqueName(ctx: Context, name: String): File {
        val stamp = SimpleDateFormat("MMdd-HHmmss", Locale.US).format(Date())
        val safe = DataFiles.safeName(name).takeLast(40)
        val base = stamp + "_" + safe.substringBeforeLast('.', safe)
        val ext = if (safe.contains('.')) "." + safe.substringAfterLast('.') else ""
        var f = File(dir(ctx), base + ext)
        var i = 1
        while (f.exists()) { f = File(dir(ctx), base + "-" + i + ext); i++ }
        return f
    }

    /** 存一个文件进收集箱。太大或工作区满了返回 null。 */
    fun add(ctx: Context, name: String, input: InputStream): File? {
        val dest = uniqueName(ctx, name)
        var written = 0L
        var tooBig = false
        try { dest.outputStream().use { out ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                written += n
                if (written > DataFiles.MAX_FILE) { tooBig = true; break }
                out.write(buf, 0, n)
            }
        } } catch (e: Throwable) { dest.delete(); throw e }   // 读到一半断了，不留半个文件
        if (tooBig || DataFiles.total(ctx) > DataFiles.MAX_TOTAL) { dest.delete(); return null }
        return dest
    }

    fun addText(ctx: Context, title: String?, text: String): File? {
        val body = (if (!title.isNullOrBlank()) title.trim() + "\n\n" else "") + text
        return add(ctx, "文字.txt", body.toByteArray(Charsets.UTF_8).inputStream())
    }

    /** 接受 files/inbox/xxx 或只写文件名。 */
    fun find(ctx: Context, name: String): File? {
        val n = name.trim().substringAfterLast('/')
        if (n.isEmpty() || n.contains("..")) return null
        return File(dir(ctx), n).takeIf { it.isFile }
    }
}

private fun ibStr(max: Int): JsonObject = buildJsonObject { put("type", "string"); put("maxLength", max) }

class InboxListTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "inbox.list", version = 1, name = "看收集箱",
        description = "列出收集箱里用户从其他应用分享过来的东西（图片、文字、PDF、Excel、压缩包等）：名字、类型、大小。名字就是工作区路径，如 files/inbox/1125-0830_账单.png，Python 可直接打开。",
        inputSchema = buildJsonObject { put("type", "object"); put("properties", buildJsonObject { }); put("additionalProperties", false) },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 10_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "查看收集箱内容"

    override fun execute(arguments: JsonObject): JsonObject {
        val items = Inbox.list(context)
        return buildJsonObject {
            put("count", items.size); if (items.size > 100) put("note", "仅列出最新的 100 项，其余 ${items.size - 100} 项未列出")
            put("items", buildJsonArray {
                for (f in items.take(100)) add(buildJsonObject {
                    put("name", Inbox.wsPath(f)); put("kind", Inbox.kindOf(f)); put("bytes", f.length())
                })
            })
            if (items.isEmpty()) put("hint", "收集箱为空：请用户在其他应用中选择“分享 → 放进 FDS 收集箱”")
        }
    }
}

class InboxReadTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "inbox.read", version = 1, name = "读收集箱中的一项",
        description = "读收集箱中的一项：文字给内容（最多约 6000 字）；图片会识别上方的文字（账单、截图、聊天记录截图都行）；" +
            "PDF、Excel、Word、压缩包不在这里读，按返回的提示用 code.exec 处理（路径 files/inbox/…）。name 用 inbox.list 给的名字。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("name", ibStr(100)) })
            put("required", buildJsonArray { add("name") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 40_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "读收集箱中的一项：" + ((arguments["name"] as? JsonPrimitive)?.contentOrNull ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val name = (arguments["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val f = Inbox.find(context, name) ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "收集箱中没有该项，请先用 inbox.list 查看")
        val kind = Inbox.kindOf(f)
        return when (kind) {
            "text" -> {
                val head = f.inputStream().use { ins -> val b = ByteArray(16_000); val n = ins.read(b); if (n > 0) b.copyOf(n) else ByteArray(0) }
                buildJsonObject {
                    put("name", Inbox.wsPath(f)); put("kind", kind)
                    put("text", DocText.decode(head).take(6000))
                    put("truncated", f.length() > head.size || head.size > 6000)
                }
            }
            "image" -> {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, o)
                if (o.outWidth <= 0) throw ToolException(ErrorCodes.EXECUTION_FAILED, "这张图片无法打开")
                var sample = 1
                while (maxOf(o.outWidth, o.outHeight) / sample > 2200) sample *= 2
                val bmp = app.fds.Upright.decode(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "这张图片无法打开")
                val t = try { ScreenOcr.recognize(bmp) } finally { bmp.recycle() }
                val text = (t?.text ?: "").replace(Regex("""\d{12,}"""), "[长数字已隐藏]").take(6000)
                buildJsonObject {
                    put("name", Inbox.wsPath(f)); put("kind", kind)
                    put("width", o.outWidth); put("height", o.outHeight)
                    put("text", text)
                    if (text.isBlank()) put("hint", "未识别到文字：可能是纯图片，或图片模糊")
                }
            }
            else -> buildJsonObject {
                put("name", Inbox.wsPath(f)); put("kind", kind); put("bytes", f.length())
                put("hint", when (kind) {
                    "pdf" -> "用 code.exec 写 Python，pypdf 读文字：PdfReader(路径).pages[i].extract_text()"
                    "excel" -> "用 code.exec 写 Python，openpyxl 读：load_workbook(路径)"
                    "word" -> "用 doc.read 读，或 code.exec 里把 docx 当 zip 读 word/document.xml"
                    "archive" -> "用 code.exec 写 Python，zipfile 列内容"
                    else -> "不认识的格式：用 code.exec 读文件头和可读字符串"
                })
            }
        }
    }
}

class InboxClearTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "inbox.clear", version = 1, name = "清理收集箱",
        description = "把整理完的东西移出收集箱（进 FDS 回收站，30 天内可恢复）。names 是 inbox.list 给的名字；或 all=true 清空。整理完不要自己清理，除非用户明确说了，并且每次都会先问用户。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("names", buildJsonObject { put("type", "array"); put("items", ibStr(100)); put("maxItems", 100) })
                put("all", buildJsonObject { put("type", "boolean") })
            })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = emptySet(),
        approval = ApprovalMode.ALWAYS, timeoutMs = 30_000, readOnly = false
    )

    private fun targets(arguments: JsonObject): List<File> {
        val all = (arguments["all"] as? JsonPrimitive)?.contentOrNull == "true"
        if (all) return Inbox.list(context)
        val names = (arguments["names"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        return names.mapNotNull { Inbox.find(context, it) }
    }

    override fun describeAction(arguments: JsonObject): String {
        val t = targets(arguments)
        return "把收集箱中的 " + t.size + " 项移进回收站（30 天内可恢复）：" + t.take(5).joinToString("、") { it.name.substringAfter('_') } + (if (t.size > 5) " 等" else "")
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val t = targets(arguments)
        if (t.isEmpty()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "未找到要清理的项")
        for (f in t) moveToRecycle(context, f)
        return buildJsonObject { put("cleared", t.size); put("left", Inbox.count(context)) }
    }
}
