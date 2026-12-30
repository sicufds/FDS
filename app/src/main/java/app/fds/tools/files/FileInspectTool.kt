package app.fds.tools.files

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * file.inspect：让 AI “看懂”任何文件。FDS 先把文件解析成文字摘要再交给 AI，不用把整个文件塞给它：
 * 压缩包/apk 列出里面有什么（apk 还读出包名、版本、权限），gguf 模型读出架构、层数、量化方式，
 * 文字和代码给开头，图片给尺寸，其它二进制给文件头和可读字符串。只读，不改文件，每次先问用户。
 */
class FileInspectTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "file.inspect", version = 1, name = "查看文件内容",
        description = "把任意一个文件解析成文字给你看，按内容认格式，不看扩展名：zip/apk/jar、7z、tar、gz、bz2、xz 列出里面的文件（query 按名字筛，offset 翻页；apk 还给包名、版本、权限、支持的 CPU）；" +
            ".npk 游戏资源包、KTX/DDS 贴图、音频视频（时长、尺寸、标题）、SQLite 数据库（有哪些表，entry 写表名看内容）；" +
            "gguf 本地模型给架构、层数、上下文长度、量化方式；文字和代码给开头；图片给尺寸；其它文件给文件头和可读字符串。" +
            "path 相对存储根目录（不知道路径先 fs.search）。传 entry 看单条目。文字按字符、hex 按字节分页（limit 默认 1024、最大 2048），把 next_offset 传给 offset 接着读。" +
            "什么格式都无法识别时，bytes 写「开始,长度」按字节看，如 0,256，一次最多 4096。" +
            "Excel/PDF 要读内容或改动，用 ws.import 放进工作区再用 Python 处理。只读，每次先问用户。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("path", buildJsonObject { put("type", "string"); put("maxLength", 300) })
                put("entry", buildJsonObject { put("type", "string"); put("maxLength", 300) })
                put("query", buildJsonObject { put("type", "string"); put("maxLength", 100) }); put("offset", buildJsonObject { put("type", "integer") }); put("limit", buildJsonObject { put("type", "integer") }); put("bytes", buildJsonObject { put("type", "string"); put("maxLength", 40) })
            })
            put("required", buildJsonArray { add("path") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER, timeoutMs = 60_000, readOnly = true
    )

    private fun arg(a: JsonObject, k: String): String? = (a[k] as? JsonPrimitive)?.contentOrNull

    override fun describeAction(arguments: JsonObject): String {
        val p = arg(arguments, "path") ?: ""
        val e = arg(arguments, "entry")?.takeIf { it.isNotBlank() }
        val size = try { FsGuard.resolveRead(context, p).takeIf { it.isFile }?.let { "（" + FileOps.sizeText(it.length()) + "）" } ?: "" } catch (x: Exception) { "" }
        return "让 AI 查看文件内容：$p$size" + (if (e != null) "中的 $e" else "") + "。只读，不会改动文件。"
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val p = arg(arguments, "path").orEmpty().trim()
        // 1.8.19：工作区里的文件（files/…，包括收集箱 files/inbox/…）也能直接看
        val inWs = if (p.startsWith("files/") || p.startsWith("repos/")) try { app.fds.tools.device.CodeWorkspace.resolve(context, p).takeIf { it.isFile } } catch (e: Exception) { null } else null
        val f = inWs ?: FsGuard.resolveRead(context, p)
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "文件不存在，或者这是个文件夹（文件夹用 fs.list；工作区中的文件写 files/…）")
        return look(f, arguments)
    }

    /** f 已经由调用的工具核对过能不能读。 */
    internal fun look(f: File, arguments: JsonObject): JsonObject {
        val entry = arg(arguments, "entry")?.trim().orEmpty()
        val head = readHead(f, 4096)
        val ext = f.extension.lowercase()
        return try {
            val from = arg(arguments, "offset")?.toIntOrNull()?.coerceAtLeast(0) ?: 0; val query = arg(arguments, "query")?.trim().orEmpty(); val pack = Packs.kind(head)
            arg(arguments, "bytes")?.takeIf { it.isNotBlank() }?.let { return dump(f, it) }
            when {
                app.fds.tools.game.Npk.refuse(head) == null -> app.fds.tools.game.Game.answer { app.fds.tools.game.Npk.open(f).use { app.fds.tools.game.Pack.inspect(it, buildJsonObject { put("entry", entry); put("query", query); put("offset", arguments["offset"] ?: JsonPrimitive(0)); if (entry.isNotEmpty()) arguments["limit"]?.let { put("limit", it) } }) } }
                pack != null && (pack != "zip" || query.isNotEmpty() || from > 0 || entry.isNotEmpty()) -> app.fds.tools.game.Game.answer { if (entry.isNotEmpty()) packEntry(f, pack, entry, arguments) else packList(f, pack, query, from) }
                Packs.name(head) == "SQLite 数据库" -> database(f, entry, from)
                app.fds.tools.game.Tex.sniff(head).first in setOf("ktx", "dds") -> app.fds.tools.game.Game.answer { val t = app.fds.tools.game.Tex.parse(app.fds.tools.game.Game.small(f)); buildJsonObject { base(f, "texture"); with(app.fds.tools.game.Game) { texture(t) } } }
                head.size >= 4 && String(head, 0, 4, Charsets.ISO_8859_1) == "GGUF" -> inspectGguf(f)
                head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() && (head[2].toInt() == 3 || head[2].toInt() == 5) ->
                    inspectZip(f, ext)
                ext in IMAGE_EXT -> inspectImage(f)
                isText(head) -> inspectText(f)
                else -> media(f) ?: inspectBinary(f, head)
            }
        } catch (e: ToolException) {
            throw e
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "解析失败：" + (e.message ?: e.javaClass.simpleName).take(100))
        }
    }

    // ---------- 通用 ----------
    private fun readHead(f: File, n: Int): ByteArray = f.inputStream().use { ins ->
        val buf = ByteArray(n)
        var got = 0
        while (got < n) { val r = ins.read(buf, got, n - got); if (r < 0) break; got += r }
        buf.copyOf(got)
    }

    private fun dump(f: File, range: String): JsonObject {
        val (at, n) = Regex("\\s*(\\d{1,15})\\s*[,，]\\s*(\\d{1,6})\\s*").matchEntire(range)?.destructured?.let { (a, b) -> a.toLong() to b.toInt() } ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "bytes 写成「开始,长度」，如 0,256")
        if (n !in 1..4096) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "一次最多看 4096 个字节"); val b = Src(f).use { it.part(at, n) }
        return buildJsonObject { base(f, Packs.name(readHead(f, 512)).ifEmpty { "binary" }); put("from", at); put("count", b.size); put("text", Packs.hex(b, at).ifEmpty { "已到文件末尾" }) }
    }

    private fun packList(f: File, kind: String, query: String, from: Int): JsonObject {
        val all = Packs.list(f, kind).let { l -> if (query.isEmpty()) l else l.filter { it.name.contains(query, true) } }; val page = all.drop(from).take(200)
        return buildJsonObject { base(f, kind); put("entries", all.size); put("files", buildJsonArray { for (i in page) add(i.name + if (i.size >= 0) "  [" + FileOps.sizeText(i.size) + "]" else "") })
            if (from + page.size < all.size) put("next_offset", from + page.size); put("hint", "看里面某个文件的内容加 entry；取到工作区用 archive.extract") }
    }
    private fun packEntry(f: File, kind: String, entry: String, arguments: JsonObject): JsonObject =
        Packs.withEntry(f, kind, entry) { item, stream ->
            buildJsonObject {
                put("kind", kind + "_entry"); put("entry", item.name)
                with(app.fds.tools.game.Pack) { streamContent(stream, item.size, arguments) }
            }
        } ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "压缩包里没有这个文件：" + entry.take(80) + "。用 query 查准确的名字")

    /** 复制一份再打开：不在原来的位置留下任何附带文件。 */
    private fun database(f: File, table: String, from: Int): JsonObject {
        if (f.length() > 200L * 1048576) throw ToolException(ErrorCodes.EXECUTION_FAILED, "数据库超过 200 MB，无法读取")
        val t = File.createTempFile("look", ".db", context.cacheDir)
        try { f.copyTo(t, true); android.database.sqlite.SQLiteDatabase.openDatabase(t.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY or android.database.sqlite.SQLiteDatabase.NO_LOCALIZED_COLLATORS) { }.use { db ->
            fun q(n: String) = "\"" + n.replace("\"", "\"\"") + "\""
            val names = db.rawQuery("SELECT name, type FROM sqlite_master WHERE type IN ('table','view') ORDER BY name", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }
            if (table.isEmpty()) return buildJsonObject { base(f, "sqlite"); put("tables", buildJsonArray { for ((n, k) in names.take(200)) { if (Thread.interrupted()) throw InterruptedException("已停止")
                val cols = try { db.rawQuery("PRAGMA table_info(" + q(n) + ")", null).use { c -> buildList { while (c.moveToNext()) add(c.getString(1) + " " + c.getString(2)) } } } catch (_: Exception) { emptyList() }
                val rows = try { android.database.DatabaseUtils.longForQuery(db, "SELECT count(*) FROM " + q(n), null) } catch (_: Exception) { -1L }
                add(n + (if (k == "view") "（视图）" else "") + "：" + (if (rows >= 0) "$rows 行；" else "") + cols.joinToString("、")) } }); put("hint", "entry 写表名看内容") }
            val n = names.firstOrNull { it.first.equals(table, true) }?.first ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这张表：$table。有：" + names.take(40).joinToString("、") { it.first })
            db.rawQuery("SELECT * FROM " + q(n) + " LIMIT 51 OFFSET " + from, null).use { c -> val out = StringBuilder(c.columnNames.joinToString("\t")); var k = 0
                while (k < 50 && out.length < 20_000 && c.moveToNext()) { out.append('\n').append((0 until c.columnCount).joinToString("\t") { i -> if (c.getType(i) == android.database.Cursor.FIELD_TYPE_BLOB) "（${c.getBlob(i)?.size ?: 0} 字节）" else c.getString(i)?.replace('\n', ' ')?.replace('\t', ' ')?.take(300) ?: "" }); k++ }
                return buildJsonObject { put("kind", "sqlite_table"); put("table", n); put("offset", from); put("text", out.toString()); if (c.moveToNext()) put("next_offset", from + k) } }
        } } catch (e: android.database.sqlite.SQLiteException) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "数据库无法打开（可能加密或损坏）") } finally { t.delete(); File(t.path + "-journal").delete() }
    }

    /** 音频、视频：系统认得就给时长、尺寸、标题。不是就返回空。 */
    private fun media(f: File): JsonObject? = try { android.media.MediaMetadataRetriever().let { m -> try { m.setDataSource(f.path)
        fun k(n: Int) = m.extractMetadata(n)?.takeIf { it.isNotBlank() }
        val ms = k(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        if (ms == null) null else buildJsonObject { val video = k(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != null; base(f, if (video) "video" else "audio"); put("mime", k(android.media.MediaMetadataRetriever.METADATA_KEY_MIMETYPE).orEmpty()); put("seconds", ms / 1000.0)
            if (video) { put("width", k(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).orEmpty()); put("height", k(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).orEmpty()); put("rotation", k(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) ?: "0"); put("has_audio", k(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null) }
            k(android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE)?.let { put("bitrate", it) }; for ((n, t) in listOf(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE to "title", android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST to "artist", android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM to "album", android.media.MediaMetadataRetriever.METADATA_KEY_DATE to "date")) k(n)?.let { put(t, it) } } } finally { m.release() } } } catch (_: Exception) { null }

    private fun isText(head: ByteArray): Boolean = head.isNotEmpty() && head.none { it.toInt() == 0 }

    private fun kotlinx.serialization.json.JsonObjectBuilder.base(f: File, kind: String) {
        put("kind", kind)
        put("name", f.name)
        put("bytes", f.length())
        put("size", FileOps.sizeText(f.length()))
    }

    private fun inspectText(f: File): JsonObject {
        var lines = 0L
        if (f.length() <= 20_000_000L) f.inputStream().buffered().use { ins -> var b = ins.read(); while (b >= 0) { if (b == 10) lines++; b = ins.read() } }
        val text = DocText.decode(readHead(f, 12_000)).take(6000)
        return buildJsonObject {
            base(f, "text")
            if (f.length() <= 20_000_000L) put("lines", lines)
            put("head", text)
            put("truncated", f.length() > 12_000)
        }
    }

    private fun inspectImage(f: File): JsonObject {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) return inspectBinary(f, readHead(f, 4096))
        return buildJsonObject {
            base(f, "image")
            put("width", o.outWidth); put("height", o.outHeight); put("mime", o.outMimeType ?: "")
            put("hint", "要缩放、裁剪、转格式、加水印：ws.import 放进工作区，用 Python 的 PIL 处理")
        }
    }

    private fun inspectBinary(f: File, head: ByteArray): JsonObject {
        val sample = readHead(f, 262_144)
        val strings = ArrayList<String>()
        val sb = StringBuilder()
        for (b in sample) {
            val c = b.toInt() and 0xFF
            if (c in 32..126) sb.append(c.toChar()) else {
                if (sb.length >= 6 && strings.size < 40) strings.add(sb.toString().take(80))
                sb.setLength(0)
            }
        }
        val magic = head.take(16).joinToString(" ") { String.format("%02x", it) }
        val hint = when {
            head.size >= 5 && String(head, 0, 5, Charsets.ISO_8859_1) == "%PDF-" -> "这是 PDF：ws.import 放进工作区，用 Python 的 pypdf 读文字、拆分、合并"
            head.size >= 15 && String(head, 0, 15, Charsets.ISO_8859_1) == "SQLite format 3" -> "这是 SQLite 数据库：ws.import 放进工作区，用 Python 的 sqlite3 查询"
            else -> ""
        }
        return buildJsonObject {
            base(f, if (hint.startsWith("这是 PDF")) "pdf" else "binary"); put("format", Packs.name(head).ifEmpty { "无法识别" }); put("bytes_hint", "按字节看：bytes 写「开始,长度」，如 0,256")
            put("magic_hex", magic)
            put("strings", buildJsonArray { for (s in strings) add(s) })
            if (hint.isNotEmpty()) put("hint", hint)
        }
    }

    // ---------- zip / apk ----------
    private fun inspectZip(f: File, ext: String): JsonObject {
        ZipFile(f).use { zip ->
            var count = 0
            var total = 0L
            val names = ArrayList<Pair<String, Long>>()
            val abis = LinkedHashSet<String>()
            var dex = 0
            val tops = LinkedHashMap<String, Int>()
            val sizes = ArrayList<Triple<String, Long, Long>>() // 名字、压缩后、原始
            val byType = LinkedHashMap<String, Long>() // 各类东西压缩后占多少
            val en = zip.entries()
            while (en.hasMoreElements()) {
                val e = en.nextElement()
                count++
                if (!e.isDirectory) {
                    val comp = if (e.compressedSize >= 0) e.compressedSize else e.size.coerceAtLeast(0)
                    sizes.add(Triple(e.name, comp, e.size.coerceAtLeast(0)))
                    val type = when {
                        e.name.startsWith("lib/") -> "原生库 lib/"
                        e.name.endsWith(".dex") -> "代码 dex"
                        e.name.startsWith("assets/") -> "assets"
                        e.name.startsWith("res/") || e.name == "resources.arsc" -> "界面资源 res"
                        e.name.startsWith("META-INF/") -> "签名和元数据"
                        else -> "其它"
                    }
                    byType[type] = (byType[type] ?: 0L) + comp
                }
                if (!e.isDirectory) total += e.size.coerceAtLeast(0)
                if (names.size < 60) names.add(e.name to e.size)
                val top = e.name.substringBefore('/', "(根目录)")
                if (tops.size < 30 || tops.containsKey(top)) tops[top] = (tops[top] ?: 0) + 1
                if (e.name.startsWith("lib/") && e.name.count { it == '/' } >= 2) abis.add(e.name.split('/')[1])
                if (e.name.matches(Regex("classes\\d*\\.dex"))) dex++
            }
            val kind = when (ext) { "apk", "xapk", "apks" -> "apk"; "docx", "xlsx", "pptx" -> "office"; else -> "zip" }
            return buildJsonObject {
                base(f, kind)
                put("entries", count)
                put("uncompressed_bytes", total)
                put("size_by_type", buildJsonArray {
                    for ((k, v) in byType.entries.sortedByDescending { it.value }) add(k + "：压缩后 " + FileOps.sizeText(v))
                })
                put("largest_files", buildJsonArray {
                    for ((n, c, o) in sizes.sortedByDescending { it.second }.take(25)) add(n + "  [压缩后 " + FileOps.sizeText(c) + "，原始 " + FileOps.sizeText(o) + "]")
                })
                put("top_level", buildJsonArray { for ((k, v) in tops) add("$k（$v 项）") })
                put("files", buildJsonArray { for ((n, s) in names) add("$n  [" + FileOps.sizeText(s.coerceAtLeast(0)) + "]") })
                if (count > names.size) put("files_truncated", "只列了前 ${names.size} 项，共 $count 项")
                if (kind == "apk") {
                    put("dex_files", dex)
                    if (abis.isNotEmpty()) put("cpu_abis", buildJsonArray { for (a in abis) add(a) })
                    put("apk", apkInfo(f))
                }
                if (kind == "office") put("hint", "要读 Word/Excel/PPT 的内容用 doc.read；要改 Excel 用 ws.import + Python")
                put("hint2", "想看里面某个文字文件的内容，再调用 file.inspect 并传 entry")
            }
        }
    }

    private fun apkInfo(f: File): JsonObject {
        val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS
        val pi = try { context.packageManager.getPackageArchiveInfo(f.path, flags) } catch (e: Exception) { null }
            ?: return buildJsonObject { put("error", "系统无法读取该 apk 的信息（可能是拆分包或已损坏）") }
        val ai = pi.applicationInfo
        if (ai != null) { ai.sourceDir = f.path; ai.publicSourceDir = f.path }
        val label = try { ai?.loadLabel(context.packageManager)?.toString() } catch (e: Exception) { null }
        return buildJsonObject {
            put("package", pi.packageName ?: "")
            if (!label.isNullOrBlank()) put("label", label)
            put("version_name", pi.versionName ?: "")
            put("version_code", pi.longVersionCode)
            if (ai != null) { put("min_sdk", ai.minSdkVersion); put("target_sdk", ai.targetSdkVersion) }
            put("permissions", buildJsonArray { for (p in (pi.requestedPermissions ?: emptyArray()).take(60)) add(p) })
            put("activities", pi.activities?.size ?: 0)
            put("services", pi.services?.size ?: 0)
            put("receivers", pi.receivers?.size ?: 0)
        }
    }

    // ---------- gguf ----------
    private val FILE_TYPES = mapOf(
        0 to "F32", 1 to "F16", 2 to "Q4_0", 3 to "Q4_1", 7 to "Q8_0", 8 to "Q5_0", 9 to "Q5_1", 10 to "Q2_K", 11 to "Q3_K_S",
        12 to "Q3_K_M", 13 to "Q3_K_L", 14 to "Q4_K_S", 15 to "Q4_K_M", 16 to "Q5_K_S", 17 to "Q5_K_M", 18 to "Q6_K", 32 to "BF16"
    )

    private class Rd(f: File) {
        private val ins = java.io.BufferedInputStream(f.inputStream(), 1 shl 16)
        fun bytes(n: Int): ByteArray {
            val b = ByteArray(n)
            var got = 0
            while (got < n) { val r = ins.read(b, got, n - got); if (r < 0) throw java.io.EOFException(); got += r }
            return b
        }
        fun skip(n: Long) {
            var left = n
            while (left > 0) { val s = ins.skip(left); if (s <= 0) { if (ins.read() < 0) throw java.io.EOFException(); left-- } else left -= s }
        }
        private fun bb(n: Int) = ByteBuffer.wrap(bytes(n)).order(ByteOrder.LITTLE_ENDIAN)
        fun u32(): Long = bb(4).int.toLong() and 0xFFFFFFFFL
        fun u64(): Long = bb(8).long
        fun f32(): Double = bb(4).float.toDouble()
        fun f64(): Double = bb(8).double
        fun str(max: Int): String {
            val len = u64()
            if (len < 0 || len > 100_000_000L) throw java.io.IOException("字符串长度不对")
            return if (len <= max) String(bytes(len.toInt()), Charsets.UTF_8) else { val s = String(bytes(max), Charsets.UTF_8); skip(len - max); s + "…" }
        }
    }

    private fun scalarSize(t: Int): Int = when (t) { 0, 1, 7 -> 1; 2, 3 -> 2; 4, 5, 6 -> 4; 10, 11, 12 -> 8; else -> -1 }

    /** 读一个值；返回可显示的内容（数组只返回长度描述）。 */
    private fun value(r: Rd, t: Int, strMax: Int): Any {
        return when (t) {
            0 -> r.bytes(1)[0].toLong() and 0xFF
            1 -> r.bytes(1)[0].toLong()
            2 -> ByteBuffer.wrap(r.bytes(2)).order(ByteOrder.LITTLE_ENDIAN).short.toLong() and 0xFFFF
            3 -> ByteBuffer.wrap(r.bytes(2)).order(ByteOrder.LITTLE_ENDIAN).short.toLong()
            4 -> r.u32()
            5 -> r.u32().toInt().toLong()
            6 -> r.f32()
            7 -> r.bytes(1)[0].toInt() != 0
            8 -> r.str(strMax)
            10, 11 -> r.u64()
            12 -> r.f64()
            9 -> {
                val et = r.u32().toInt()
                val n = r.u64()
                val sz = scalarSize(et)
                if (sz > 0) r.skip(n * sz) else if (et == 8) { for (i in 0 until n) { val l = r.u64(); r.skip(l) } } else throw java.io.IOException("不支持的数组类型")
                "数组 $n 项"
            }
            else -> throw java.io.IOException("不认识的数据类型 $t")
        }
    }

    private fun inspectGguf(f: File): JsonObject {
        val r = Rd(f)
        r.bytes(4)
        val version = r.u32()
        if (version < 2 || version > 3) throw ToolException(ErrorCodes.EXECUTION_FAILED, "不支持的 GGUF 版本 $version")
        val tensors = r.u64()
        val kvCount = r.u64()
        val shown = LinkedHashMap<String, Any>()
        var arch = ""
        var i = 0L
        try {
            while (i < kvCount && i < 5000) {
                val key = r.str(120)
                val t = r.u32().toInt()
                val keep = key.startsWith("general.") || key.endsWith(".context_length") || key.endsWith(".embedding_length") ||
                    key.endsWith(".block_count") || key.endsWith(".attention.head_count") || key.endsWith(".attention.head_count_kv") ||
                    key.endsWith(".feed_forward_length") || key.endsWith(".expert_count") || key == "tokenizer.ggml.model" ||
                    key == "tokenizer.chat_template" || key == "tokenizer.ggml.tokens"
                val v = value(r, t, if (key == "tokenizer.chat_template") 400 else 160)
                if (keep) {
                    if (key == "general.architecture") arch = v.toString()
                    shown[key] = if (key == "general.file_type" && v is Long) (FILE_TYPES[v.toInt()] ?: "类型 $v") else v
                }
                i++
            }
        } catch (e: Exception) {
            shown["_解析中断"] = (e.message ?: e.javaClass.simpleName).take(60)
        }
        val ramGb = f.length() / 1073741824.0
        return buildJsonObject {
            base(f, "gguf")
            put("gguf_version", version)
            put("tensors", tensors)
            put("metadata_items", kvCount)
            if (arch.isNotEmpty()) put("architecture", arch)
            put("info", buildJsonObject { for ((k, v) in shown) put(k, v.toString()) })
            put("ram_hint", String.format("加载这个模型大约要 %.1f GB 以上的内存（再加上对话的缓存）", ramGb))
        }
    }

    companion object {
        private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic")
    }
}
