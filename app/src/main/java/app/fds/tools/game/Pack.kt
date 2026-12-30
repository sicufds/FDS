package app.fds.tools.game

import android.content.Context
import app.fds.tools.device.CodeWorkspace
import app.fds.tools.files.DocText
import app.fds.tools.files.Packs
import app.fds.tools.files.Src
import app.fds.tools.files.ZipSlice
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.io.InputStream

/** 看和取资源包：单独的文件、安装包或压缩包里的都走这里，包放在哪由调用的工具决定。 */
internal object Pack {
    /** inner：包在 zip / 安装包里的位置，空 = file 自己就是资源包。 */
    fun open(c: Context, file: File, inner: String): Npk {
        if (inner.isEmpty()) return try { Npk.open(file) } catch (e: Unsupported) {
            val l = if (Packs.kind(Src(file).use { it.part(0, 16) }) == "zip") Packs.list(file, "zip").filter { it.name.endsWith(".npk", true) } else emptyList()
            throw if (l.isEmpty()) e else Unsupported("这是压缩包，其中包含资源包。请用 inner 指定：" + l.take(20).joinToString("、") { it.name }) }
        val at = ZipSlice.find(file, inner) ?: throw Broken("里面没有 $inner")
        if (at.stored) return Npk.open(file, at.offset, at.size)
        // 压缩着的不能跳着读，先解到临时文件，关掉时删
        if (at.size > 512L * 1048576) throw Unsupported("$inner 在里面是压缩着的，又超过 512 MB，无法读取")
        val t = File.createTempFile("pack", ".npk", c.cacheDir)
        return try { java.util.zip.ZipFile(file).use { z -> z.getInputStream(z.getEntry(inner)).use { i -> t.outputStream().use { i.copyTo(it, 1 shl 16) } } }; Npk.open(t).also { it.temp = t } } catch (e: Throwable) { t.delete(); throw e }
    }

    fun inspect(p: Npk, a: JsonObject): JsonObject {
        val one = Game.s(a, "entry"); if (one.isNotEmpty()) return entry(p, one, a)
        val only = Game.s(a, "format").lowercase().trimStart('.'); val q = Game.s(a, "query").lowercase(); val from = Game.n(a, "offset", 0).coerceAtLeast(0); val max = Game.n(a, "limit", 50).coerceIn(1, 200)
        val named = p.entries.firstOrNull()?.name != null; val kinds = HashMap<String, Int>(); val zips = HashMap<String, Int>(); val bad = HashMap<String, Int>(); val rows = ArrayList<JsonObject>(); var hit = 0; var raw = 0L
        fun HashMap<String, Int>.more(k: String) = merge(k, 1, Int::plus)
        // 有文件名时按扩展名统计，几万个资源不用逐个解开看开头
        for (e in p.entries) {
            if (e.id % 256 == 0) Game.stopped()
            val ext = if (named) e.key.substringAfterLast('/').substringAfterLast('.', "?").lowercase() else ""
            var seen: Pair<String, String>? = null; fun look() = seen ?: (if (e.problem != null) "?" to "" else Tex.sniff(p.head(e))).also { seen = it }
            val kind = if (named) ext else look().first; raw += e.size
            kinds.more(if (e.size == 0L) "空" else kind); zips.more(e.zipName); e.problem?.let { bad.more(it) }
            if (only.isNotEmpty() && kind != only || q.isNotEmpty() && !e.key.lowercase().contains(q)) continue
            if (hit++ in from until from + max) rows.add(buildJsonObject { val (k, note) = look()
                put("id", e.id); put("name", e.key); put("format", if (k == "?" || k == "bin") kind.ifEmpty { k } else k); if (note.isNotEmpty()) put("detail", note); put("compression", e.zipName); put("stored", e.stored); put("size", e.size)
                put("supported", e.problem == null); e.problem?.let { put("reason", it) } })
        }
        fun top(m: Map<String, Int>) = buildJsonObject { m.entries.sortedByDescending { it.value }.take(30).forEach { put(it.key, it.value) } }
        return buildJsonObject {
            put("supported", true); put("type", "NXPK"); put("count", p.count); put("file_bytes", p.length); put("raw_bytes", raw); put("has_names", named); put("mode_fields", p.fields.joinToString(","))
            put("formats", top(kinds)); put("compressions", top(zips)); if (bad.isNotEmpty()) put("unsupported", top(bad))
            val (z, r) = p.sums(); put("checksum", "存储：${z?.label ?: "未知"}；原始：${r?.label ?: "未知"}")
            put("matched", hit); put("entries", JsonArray(rows)); if (hit > from + rows.size) put("next_offset", from + rows.size)
            if (hit > 0) put("hint", "看其中一个的内容加 entry：写文件名，或 id:编号；取出使用 archive.extract")
        }
    }

    /**
     * 按编号或名字选一个。`id:3`、`name:00019560` 明确指定；不写前缀时先按名字，再按编号。
     * 同一个写法既是某个文件的名字，又是另一个文件的编号时不替调用方猜，直接报出来。开头带 0 的数字不会是编号。
     */
    internal fun <T> choose(list: List<T>, one: String, id: (T) -> Int, key: (T) -> String): Pair<T, String> {
        fun after(vararg pre: String) = pre.firstOrNull { one.startsWith(it, true) }?.let { one.substring(it.length).trim() }
        fun number(s: String) = s.toIntOrNull()?.takeIf { it.toString() == s }?.let { n -> list.getOrNull(n)?.takeIf { id(it) == n } ?: list.firstOrNull { id(it) == n } }
        fun named(s: String): T? { val k = s.replace('\\', '/').trimStart('/')
            return list.firstOrNull { key(it).equals(k, true) } ?: list.filter { key(it).endsWith("/$k", true) }.singleOrNull() }
        fun none(): Nothing = throw Broken("包里没有「$one」（共 ${list.size} 个，编号从 0 开始）")
        after("id:", "编号:", "编号：")?.let { return (number(it) ?: none()) to "id" }
        after("name:", "名称:", "名称：")?.let { return (named(it) ?: none()) to "name" }
        val n = number(one); val k = named(one)
        if (n != null && k != null && id(n) != id(k)) throw Broken("「$one」既是编号 ${id(n)}（名称 ${key(n)}），又是编号 ${id(k)} 的名称。请写 id:$one 或 name:$one 明确指定")
        return if (k != null) k to "name" else (n ?: none()) to "id"
    }

    private fun entry(p: Npk, one: String, a: JsonObject): JsonObject { val (e, by) = choose(p.entries, one, { it.id }, { it.key }); val d = p.data(e)
        return buildJsonObject { put("supported", true); put("id", e.id); put("name", e.key); put("matched_by", by); put("compression", e.zipName); content(d, d.size.toLong(), a) } }

    // 单页给外部接口的 20000 字符预算留出地址、ASCII、JSON 转义和元数据的空间。
    private const val DEFAULT_HEX = 1024
    private const val MAX_HEX = 2048
    private const val PREVIEW = 3_000_000

    /** 普通压缩包和 APK 的预读区只用于辨认格式。保留后续流，不能把预读上限当成 EOF。 */
    fun JsonObjectBuilder.streamContent(input: InputStream, size: Long, a: JsonObject) {
        val d = Packs.prefix(input, if (size in 0L..PREVIEW.toLong()) size.toInt() else PREVIEW)
        val total = if (size < 0 && d.size < PREVIEW) d.size.toLong() else size
        content(d, total, a, input)
    }

    /** 文字的 offset 仍按字符计算。二进制的 offset、count、next_offset 都按解压后的字节计算。 */
    private fun JsonObjectBuilder.content(d: ByteArray, size: Long, a: JsonObject, tail: InputStream? = null) {
        val offset = Game.s(a, "offset").ifEmpty { "0" }.toLongOrNull()?.coerceAtLeast(0L) ?: Game.bad("offset 要写整数")
        if (size >= 0) put("size", size)
        if (d.isNotEmpty() && d.take(4096).none { it.toInt() == 0 } && Tex.sniff(d).first in setOf("txt", "json", "xml", "bin")) {
            val t = DocText.decode(d); if (t.take(4000).count { it == '\uFFFD' } <= 4) { val from = minOf(offset, t.length.toLong()).toInt(); val end = minOf(t.length, from + 6000)
                put("format", Tex.sniff(d).first.let { if (it == "bin") "txt" else it }); put("total_chars", t.length); put("offset", from); put("text", t.substring(from, end)); if (end < t.length) put("next_offset", end); if (size < 0 || size > d.size) put("note", "只读了前 ${d.size} 字节"); return }
        }
        val limit = Game.n(a, "limit", DEFAULT_HEX).coerceIn(1, MAX_HEX)
        val at = if (size < 0) offset else minOf(offset, size)
        val page = binaryPage(d, tail, at, limit)
        val count = minOf(limit, page.size)
        put("offset", at)
        put("count", count)
        if (page.size > count) put("next_offset", at + count)
        else if (size >= 0 && at + count < size) throw Broken("条目提前结束")
        else if (size < 0 && count > 0) put("size", at + count)
        put("hex", Packs.hex(page.copyOf(count), at))
        put("format", Packs.name(d).ifEmpty { "无法识别" })
        try {
            val t = Tex.parse(d)
            val info = buildJsonObject { with(Game) { texture(t) } }
            // 特别长的贴图注释不能挤掉 hex 尾部，否则按 next_offset 续读会漏字节。
            for ((key, value) in info) {
                if (key == "metadata" && value.toString().length > 4096) put("metadata_omitted", true)
                else put(key, value)
            }
        } catch (_: Unsupported) { } catch (_: Broken) { }
    }

    /** 多读 1 字节判断还有没有下一页，兼容解压前不知道总长度的 gzip。 */
    private fun binaryPage(head: ByteArray, tail: InputStream?, at: Long, limit: Int): ByteArray {
        val start = minOf(at, head.size.toLong()).toInt()
        val n = minOf(head.size - start, limit + 1)
        val first = head.copyOfRange(start, start + n)
        if (tail == null || n == limit + 1) return first
        var left = at - start
        while (left > 0) {
            Game.stopped()
            val skipped = tail.skip(minOf(left, 65536L))
            if (skipped > 0) left -= skipped
            else if (tail.read() < 0) return ByteArray(0) else left--
        }
        return first + Packs.prefix(tail, limit + 1 - n)
    }

    fun extract(c: Context, p: Npk, a: JsonObject, title: String): JsonObject {
        val ids = Game.ids(a); val only = Game.s(a, "format").lowercase().trimStart('.'); val q = Game.s(a, "query").lowercase()
        if (ids.isEmpty() && only.isEmpty() && q.isEmpty()) Game.bad("写 ids（要导出的编号）、format（如 ktx）或 query（文件名中的字）")
        val to = Game.s(a, "out").trimEnd('/').ifEmpty { "files/unpacked/" + Game.folder(title) }; val dir = Game.workspace(c, to, "out"); if (dir.isFile) Game.bad("out 要写文件夹")
        val all = if (ids.isNotEmpty()) ids.distinct().map { p.entries.getOrNull(it) ?: Game.bad("包里没有第 $it 个资源（共 ${p.count} 个，从 0 开始）") }
            else p.entries.filter { if (it.id % 256 == 0) Game.stopped(); it.problem == null && (q.isEmpty() || it.key.lowercase().contains(q)) && (only.isEmpty() || (if (it.name != null) it.name.endsWith(".$only", true) else Tex.sniff(p.head(it)).first == only)) }
        val from = Game.n(a, "offset", 0).coerceAtLeast(0); val pick = all.drop(from).take(500); Game.room(c, pick.sumOf { it.size }); dir.mkdirs()
        val done = ArrayList<JsonObject>(); val failed = ArrayList<JsonObject>(); val png = Game.yes(a, "png")
        for (e in pick) { Game.stopped()
            try {
                val d = p.data(e); val kind = Tex.sniff(d).first.let { if (it == "?") "bin" else it }
                // 包里的文件名只取最后一段，前面加编号：不会写到别的文件夹，也不会重名
                val base = "%06d_".format(java.util.Locale.US, e.id) + Game.folder(e.key.substringAfterLast('/')); val name = if (base.endsWith(".$kind", true) || kind in setOf("bin", "txt") && '.' in e.key.substringAfterLast('/')) base else "$base.$kind"
                val f = File(dir, name); Game.save(f, d); var shown = ""
                if (png && kind in setOf("ktx", "dds")) shown = try { val g = File(dir, name.substringBeforeLast('.') + ".png"); Game.save(g, Png.write(Tex.parse(d).pixels())); CodeWorkspace.rel(c, g) } catch (x: Unsupported) { "无法转换：" + x.message } catch (x: Broken) { "无法转换：" + x.message }
                done.add(buildJsonObject { put("id", e.id); put("name", e.key); put("path", CodeWorkspace.rel(c, f)); put("bytes", d.size); if (shown.isNotEmpty()) put("png", shown) })
            } catch (x: Unsupported) { failed.add(buildJsonObject { put("id", e.id); put("reason", x.message) }) } catch (x: Broken) { failed.add(buildJsonObject { put("id", e.id); put("reason", x.message) }) }
        }
        return buildJsonObject { put("dir", to); put("extracted", done.size); put("files", JsonArray(done.take(100))); if (done.size > 100) put("note", "只列了前 100 个，其余也在 dir 里，文件名开头就是编号")
            if (failed.isNotEmpty()) put("failed", JsonArray(failed.take(100))); if (all.size > from + pick.size) put("next_offset", from + pick.size) }
    }

    /** 普通压缩包：名字含 query 的全部取到工作区，保留里面的文件夹。 */
    fun unpack(c: Context, src: File, kind: String, a: JsonObject): JsonObject {
        val q = Game.s(a, "query").lowercase(); val only = Game.s(a, "format").lowercase().trimStart('.'); if (Game.ids(a).isNotEmpty()) Game.bad("这是 $kind 压缩包，没有编号。用 query 写文件名中的字，或用 format 写扩展名；全部取出写 query=\"*\"")
        if (q.isEmpty() && only.isEmpty()) Game.bad("写 query（文件名中的字，全部取出写 *）或 format（扩展名）"); val out = Game.s(a, "out").trimEnd('/')
        val folder = Game.folder(src.nameWithoutExtension); val dir = if (out.isEmpty()) File(CodeWorkspace.root(c), "files/unz/$folder") else Game.workspace(c, out, "out"); if (dir.isFile) Game.bad("out 要写文件夹")
        val limit = 500L * 1048576; Game.room(c, minOf(limit, src.length())); val got = ArrayList<String>(); val skipped = ArrayList<String>(); val home = dir.canonicalFile
        val n = Packs.save(src, kind, { (q == "*" || q.isEmpty() || it.name.lowercase().contains(q)) && (only.isEmpty() || it.name.endsWith(".$only", true)) }, { i ->
            // 名字里带 .. 或绝对路径的不写到别处去
            val parts = i.name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }; val t = File(dir, parts.joinToString("/"))
            if (parts.isEmpty() || ".." in parts || !t.canonicalPath.startsWith(home.path + File.separator)) { skipped.add(i.name.take(100)); null } else t.also { got.add(CodeWorkspace.rel(c, it)) } }, limit)
        return buildJsonObject { put("type", kind); put("dir", CodeWorkspace.rel(c, dir)); put("extracted", n); put("files", JsonArray(got.take(100).map(::JsonPrimitive))); if (got.size > 100) put("note", "只列了前 100 个，其余也在 dir 里"); if (skipped.isNotEmpty()) put("skipped", JsonArray(skipped.take(20).map(::JsonPrimitive))) }
    }
}
