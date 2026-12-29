package app.fds.tools.game

import android.content.Context
import app.fds.CageRuntime
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolException
import app.fds.tools.files.Packs
import app.fds.tools.files.Src
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** 在整个包里找文字，以及给包或文件夹记一份清单、比较前后两份。只读，加密的内容只计数。 */
internal object PackScan {
    val IDS = setOf("archive.search", "archive.snapshot", "archive.diff")
    private const val BUDGET_MS = 60_000L; private const val HITS = 100; private const val ONE = 64 * 1024 * 1024

    /** 不区分编码：按 UTF-8、UTF-16LE、GBK 各找一遍。英文字母不分大小写。 */
    class Needle(text: String) {
        val forms = listOf("UTF-8" to text.toByteArray(), "UTF-16LE" to text.toByteArray(Charsets.UTF_16LE), "GBK" to try { text.toByteArray(charset("GBK")) } catch (_: Exception) { ByteArray(0) })
            .filter { it.second.isNotEmpty() }.distinctBy { it.second.toList() }.map { (n, b) -> n to ByteArray(b.size) { low(b[it]) } }
        /** 第一处位置和编码，以及总共几处（最多数到 1000）。 */
        fun find(d: ByteArray): Triple<Int, String, Int>? { var best: Triple<Int, String, Int>? = null
            for ((name, n) in forms) { var at = next(d, n, 0); if (at < 0) continue; val first = at; var k = 0; while (at >= 0 && k < 1000) { k++; at = next(d, n, at + n.size) }; if (best == null || first < best.first) best = Triple(first, name, k) }
            return best }
        private fun next(d: ByteArray, n: ByteArray, from: Int): Int { val a = n[0]; var i = from; val end = d.size - n.size
            while (i <= end) { if (low(d[i]) == a) { var k = 1; while (k < n.size && low(d[i + k]) == n[k]) k++; if (k == n.size) return i }; i++ }; return -1 }
        private fun low(b: Byte): Byte = if (b in 65..90) (b + 32).toByte() else b
    }
    private fun around(d: ByteArray, at: Int, enc: String): String { val from = maxOf(0, at - 40).let { if (enc == "UTF-16LE" && (at - it) % 2 != 0) it + 1 else it }; val to = minOf(d.size, at + 120)
        return String(d, from, to - from, charset(enc)).map { if (it.isISOControl() || it == '\uFFFD') ' ' else it }.joinToString("").trim().replace(Regex(" {3,}"), "  ") }

    /** 一个包：NPK 可以从任意位置接着找；其他压缩包按顺序走。 */
    class Row(val id: Int, val name: String, val size: Long, val problem: String?, val data: () -> ByteArray)

    fun search(rows: Sequence<Row>, total: Int?, a: JsonObject): JsonObject {
        val q = Game.s(a, "query"); if (q.isBlank()) Game.bad("query 写要查找的文字"); val scope = Game.s(a, "scope").ifEmpty { "text" }; if (scope !in setOf("name", "text")) Game.bad("scope 只能是 name 或 text")
        val from = Game.n(a, "cursor", 0).coerceAtLeast(0); val needle = Needle(q); val end = System.nanoTime() + BUDGET_MS * 1_000_000; val hits = ArrayList<JsonObject>(); var next = -1; var seen = 0; var bytes = 0L; val skipped = HashMap<String, Int>()
        for (r in rows) { if (r.id < from) continue; if (hits.size >= HITS || r.id % 16 == 0 && System.nanoTime() > end && r.id > from) { next = r.id; break }; Game.stopped()
            if (scope == "name") { seen++; if (r.name.contains(q, true)) hits.add(buildJsonObject { put("id", r.id); put("name", r.name); put("size", r.size) }); continue }
            val why = if (r.problem != null) (if ("加密" in r.problem) "加密" else "格式不支持") else if (r.size > ONE) "超过 ${ONE shr 20} MB" else null
            if (why != null) { skipped.merge(why, 1, Int::plus); continue }
            val d = try { r.data() } catch (_: Unsupported) { skipped.merge("格式不支持", 1, Int::plus); continue } catch (_: Broken) { skipped.merge("已损坏", 1, Int::plus); continue }
            seen++; bytes += d.size; needle.find(d)?.let { (at, enc, n) -> hits.add(buildJsonObject { put("id", r.id); put("name", r.name); put("size", d.size); put("offset", at); put("matches", n); put("encoding", enc); put("text", around(d, at, enc)) }) } }
        return buildJsonObject { put("supported", true); put("scope", scope); put("hits", JsonArray(hits)); put("hit_count", hits.size); put("searched_entries", seen); if (scope == "text") put("searched_bytes", bytes); total?.let { put("total_entries", it) }
            if (skipped.isNotEmpty()) put("skipped", buildJsonObject { skipped.forEach { (k, v) -> put(k, v) } })
            if (next >= 0) { put("next_cursor", next); put("complete", false) } else put("complete", true)
            if (scope == "text") put("note", "仅按字面查找未加密的内容；文件内部自带压缩或加密时无法匹配，未命中不代表不存在") }
    }
    fun rows(p: Npk) = p.entries.asSequence().map { e -> Row(e.id, e.key, e.size, e.problem) { p.data(e) } }

    /** 普通压缩包。zip 直接读，其他的一个一个取。 */
    fun <T> packed(f: File, kind: String, use: (Sequence<Row>, Int) -> T): T = if (kind == "zip") java.util.zip.ZipFile(f).use { z -> val l = z.entries().asSequence().filter { !it.isDirectory }.toList()
            use(l.asSequence().mapIndexed { i, e -> Row(i, e.name, e.size, null) { z.getInputStream(e).use { it.readBytes() } } }, l.size) }
        else { val l = Packs.list(f, kind); if (l.size > 2000) throw Unsupported("$kind 压缩包中的文件超过 2000 个，请先解压到工作区"); use(l.asSequence().mapIndexed { i, x -> Row(i, x.name, x.size, null) { Packs.read(f, kind, x.name, ONE)?.second ?: ByteArray(0) } }, l.size) }

    // ---- 清单 ----
    private class Line(val name: String, val size: Long, val mark: String)
    private fun dir(c: Context) = File(c.filesDir, "snapshots").also { it.mkdirs() }
    private fun owner() = CageRuntime.caller()?.subject?.ifEmpty { null } ?: ("local:" + app.fds.Workspaces.currentId())
    private fun save(c: Context, source: String, lines: List<Line>, more: JsonObject = JsonObject(emptyMap())): JsonObject {
        val old = dir(c).listFiles().orEmpty().sortedByDescending { it.lastModified() }; old.drop(49).forEach { it.delete() }
        val id = "snap" + java.util.UUID.randomUUID().toString().replace("-", "").take(10); val at = System.currentTimeMillis()
        GZIPOutputStream(File(dir(c), id).outputStream()).bufferedWriter().use { w -> w.write(listOf(owner(), source.replace('\n', ' '), at).joinToString("\n") + "\n"); for (l in lines) w.write(l.name.replace('\n', ' ').replace('\t', ' ') + "\t" + l.size + "\t" + l.mark + "\n") }
        return buildJsonObject { put("snapshot_id", id); put("source", source); put("created_at", at); put("count", lines.size); put("bytes", lines.sumOf { it.size }); put("with_checksum", lines.count { !it.mark.startsWith("?") }); more.forEach { (k, v) -> put(k, v) }; put("note", "已保存文件清单。稍后再保存一份，用 archive.diff 比较变化。最多保留最近 50 份") }
    }
    private class Snap(val source: String, val at: Long, val lines: Map<String, Line>)
    private fun load(c: Context, id: String): Snap { val f = File(dir(c), id).takeIf { Regex("snap[0-9a-f]{10}").matches(id) && it.isFile } ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这份清单：" + id.take(30))
        GZIPInputStream(f.inputStream()).bufferedReader().use { r -> if (r.readLine() != owner()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这份清单：$id"); val source = r.readLine(); val at = r.readLine().toLong(); val m = LinkedHashMap<String, Line>()
            r.forEachLine { l -> val p = l.split('\t'); if (p.size == 3) { var k = p[0]; var n = 2; while (k in m) k = p[0] + " #" + n++; m[k] = Line(p[0], p[1].toLong(), p[2]) } }; return Snap(source, at, m) } }

    fun snapshot(c: Context, source: String, p: Npk): JsonObject = save(c, source, p.entries.map { Line(it.key, it.size, if (it.rawSum == 0 && it.storedSum == 0) "?" + it.stored else "%08x%08x".format(it.rawSum, it.storedSum)) },
        buildJsonObject { put("protected", p.entries.count { "加密" in it.problem.orEmpty() }) })
    fun snapshotFile(c: Context, source: String, f: File): JsonObject {
        if (f.isDirectory) { val l = ArrayList<Line>(); val base = f.path.length + 1; for (x in f.walkTopDown().onEnter { it == f || !java.nio.file.Files.isSymbolicLink(it.toPath()) }) { if (!x.isFile) continue; Game.stopped(); if (l.size >= 200_000) throw Unsupported("文件夹中的文件超过 20 万个"); l.add(Line(x.path.substring(base), x.length(), "?" + x.lastModified())) }; return save(c, source, l) }
        val head = Src(f).use { it.part(0, 512) }; if (Npk.refuse(head) == null) return Npk.open(f).use { snapshot(c, source, it) }
        return when (val k = Packs.kind(head)) { null -> throw Unsupported("「${source.substringAfterLast('/')}」不是可识别的资源包或压缩包")
            "zip" -> java.util.zip.ZipFile(f).use { z -> save(c, source, z.entries().asSequence().filter { !it.isDirectory }.map { Line(it.name, it.size, "%08x".format(it.crc)) }.toList()) }
            else -> save(c, source, Packs.list(f, k).map { Line(it.name, it.size, "?") }) } }

    fun diff(c: Context, a: JsonObject): JsonObject { val x = load(c, Game.s(a, "before")); val y = load(c, Game.s(a, "after")); val from = Game.n(a, "offset", 0).coerceAtLeast(0)
        val rows = ArrayList<Triple<String, String, Line>>(); var same = 0; var unsure = 0
        for ((k, l) in y.lines) { val o = x.lines[k]; if (o == null) rows.add(Triple("added", k, l)) else if (o.size != l.size || o.mark != l.mark) rows.add(Triple("changed", k, l)) else if (l.mark == "?") unsure++ else same++ }
        for ((k, l) in x.lines) if (k !in y.lines) rows.add(Triple("removed", k, l))
        val page = rows.drop(from).take(200)
        return buildJsonObject { put("before", x.source); put("after", y.source); put("before_at", x.at); put("after_at", y.at); if (x.source != y.source) put("warning", "两份清单的来源不同")
            for (k in listOf("added", "removed", "changed")) put(k, rows.count { it.first == k }); put("unchanged", same); if (unsure > 0) put("undetermined", unsure)
            put("entries", buildJsonArray { page.forEach { (k, n, l) -> add(buildJsonObject { put("change", k); put("name", n); put("size", l.size); if (k == "changed") put("size_before", x.lines.getValue(n).size) }) } }); if (from + page.size < rows.size) put("next_offset", from + page.size)
            put("note", "依据名称、大小、校验值或修改时间判断。清单相同仅表示未观察到变化") } }

    fun of(c: Context, f: File, inner: String, a: JsonObject): JsonObject { val head = Src(f).use { it.part(0, 512) }; val kind = Packs.kind(head)
        return if (inner.isEmpty() && Npk.refuse(head) != null && kind != null) packed(f, kind) { r, n -> search(r, n, a) } else Pack.open(c, f, inner).use { search(rows(it), it.count, a) } }
}

class ArchiveSearchTool(private val context: Context) : Tool {
    override val descriptor = with(Game) { tool("archive.search", "在包中查找", "在资源包（.npk）或压缩包的全部文件中查找文字。scope=text（默认）查找文件内容，scope=name 查找文件名；按字面匹配，不区分英文大小写，自动尝试 UTF-8、UTF-16、GBK。" +
        "path 写 files/…、手机路径 Download/…，或已安装应用 安装包:包名/assets/…；包在 zip 或 apk 中时，inner 写其中的位置。未查完时返回 next_cursor，写入 cursor 继续。结果写明已查找和跳过的数量。", RiskLevel.LOW, true, listOf("path", "query")) { str("path"); str("inner"); str("query", 200); str("scope", 10); int("cursor") } }
    override fun describeAction(arguments: JsonObject) = "在 ${Game.s(arguments, "path")} 中查找「${Game.s(arguments, "query")}」"
    override fun execute(arguments: JsonObject): JsonObject = Game.answer { PackScan.of(context, Game.source(context, Game.s(arguments, "path")), Game.s(arguments, "inner"), arguments) }
}

class ArchiveSnapshotTool(private val context: Context) : Tool {
    override val descriptor = with(Game) { tool("archive.snapshot", "保存文件清单", "记录资源包、压缩包或文件夹当前包含的文件（名称、大小、校验值或修改时间），返回 snapshot_id，用于稍后通过 archive.diff 比较变化。不复制文件内容。" +
        "path 写 files/…、手机路径 Download/…，或 安装包:包名/assets/…。", RiskLevel.LOW, true, listOf("path")) { str("path") } }
    override fun describeAction(arguments: JsonObject) = "记录 ${Game.s(arguments, "path")} 的文件清单"
    override fun execute(arguments: JsonObject): JsonObject = Game.answer { val p = Game.s(arguments, "path"); val f = if (Game.inWorkspace(p)) app.fds.tools.device.CodeWorkspace.resolve(context, p) else app.fds.tools.files.FsGuard.resolveRead(context, p)
        if (!f.exists()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这个文件或文件夹：$p"); PackScan.snapshotFile(context, p, f) }
}

class ArchiveDiffTool(private val context: Context) : Tool {
    override val descriptor = with(Game) { tool("archive.diff", "比较文件清单", "比较两份 archive.snapshot 清单，列出新增、移除和变化的文件。before、after 写 snapshot_id，offset 翻页。", RiskLevel.LOW, true, listOf("before", "after")) { str("before", 40); str("after", 40); int("offset") } }
    override fun describeAction(arguments: JsonObject) = "比较两份文件清单"
    override fun execute(arguments: JsonObject): JsonObject = Game.answer { PackScan.diff(context, arguments) }
}
