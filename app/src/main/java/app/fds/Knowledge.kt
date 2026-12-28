package app.fds

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * 1.9.208：每个智能体的「资料库」——用户喂语料。
 * 把文字资料（笔记、范文、设定、说明书……）放进来，它做事时会先在里面找相关的几段参考。
 * 全在本机、不联网、不花钱；不需要显卡，也不需要懂训练。这是「训练」最省事的一种形式。
 * 只有选中的几段会随任务发给它用的 AI。
 */
object Knowledge {
    const val MAX_FILE = 2L * 1024 * 1024
    const val MAX_FILES = 200
    private const val CHUNK = 500
    val TEXT_EXT = setOf("txt", "md", "markdown", "csv", "json", "html", "htm", "xml", "log", "srt", "kt", "py", "java", "js", "ts")

    fun dir(c: Context, agent: String): File =
        File(File(c.applicationContext.filesDir, "knowledge"), AgentAvatars.safe(agent)).apply { mkdirs() }

    fun files(c: Context, agent: String): List<File> =
        dir(c, agent).listFiles()?.filter { it.isFile }?.sortedBy { it.name } ?: emptyList()

    enum class Got { NEW, /** 有同名的，另起了名字。 */ RENAMED, /** 一模一样的已经有了。 */ SAME, FAILED }
    /** 放一份资料的结果。name：存成的名字；没放进时是原来的名字。 */
    class Added(val name: String, val got: Got, val why: String = "")

    private fun safe(name: String) = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")

    /** 存成什么名字：太长只截前面，后缀留着；taken 说有同名的，就加 (2)、(3)。 */
    internal fun nameFor(name: String, office: Boolean, taken: (String) -> Boolean): String {
        val ext = "." + safe(name.substringAfterLast('.')) + if (office) ".txt" else ""
        var stem = safe(name.substringBeforeLast('.')).trim().take(60); if (stem.isNotEmpty() && stem.last().isHighSurrogate()) stem = stem.dropLast(1); if (stem.isEmpty()) stem = "资料"
        var out = stem + ext; var n = 2
        while (taken(out)) out = stem + " (" + n++ + ")" + ext
        return out
    }

    /** 最多读到上限多一个字节就停：大文件不会先整个读进内存。超了返回 null。 */
    internal fun readUpTo(ins: java.io.InputStream, limit: Long = MAX_FILE, stopped: () -> Boolean = { false }): ByteArray? {
        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(64 * 1024)
        while (true) {
            if (stopped()) throw java.util.concurrent.CancellationException()
            val k = ins.read(buf, 0, minOf(buf.size.toLong(), limit + 1 - out.size()).toInt())
            if (k < 0) return out.toByteArray()
            out.write(buf, 0, k)
            if (out.size() > limit) return null
        }
    }

    /** 加一份资料。要读文件，在后台线程调用。 */
    fun add(c: Context, agent: String, uri: Uri, name: String, stopped: () -> Boolean = { false }): Added =
        add(dir(c, agent), c.cacheDir, name, stopped) { c.contentResolver.openInputStream(uri) }

    internal fun add(to: File, temp: File, name: String, stopped: () -> Boolean = { false }, open: () -> java.io.InputStream?): Added {
        fun no(why: String) = Added(name, Got.FAILED, why)
        val ext = name.substringAfterLast('.', "").lowercase(); val office = ext in OFFICE_EXT
        if (ext !in TEXT_EXT && !office) return no("暂时只收文字文件（txt、md、csv、json、html 等）和 Word / Excel / PPT。PDF 可以先让 AI 转成 txt。")
        var tmp: File? = null
        return try {
            val raw = (open() ?: return no("读不了这个文件")).use { readUpTo(it, stopped = stopped) } ?: return no("单份最大 2MB，这份太大了，可以拆成几份")
            // 1.9.212：Word / Excel / PPT 抽出文字存成 .txt（原文件不存）
            val bytes = if (!office) app.fds.tools.files.DocText.decode(raw).toByteArray() else officeText(ext, raw).also { if (it.isBlank()) return no("这个文件里没读到文字") }.toByteArray()
            if (bytes.size > 2 * MAX_FILE) return no("里面的文字太多了，可以拆成几份")
            // 先完整写到一边，再换名放进来：写到一半断了，已有的资料不受影响
            val t = File.createTempFile("kb-", null, temp); tmp = t; t.writeBytes(bytes)
            if (stopped()) throw java.util.concurrent.CancellationException()
            synchronized(this) {
                val have = to.listFiles().orEmpty().filter { it.isFile }
                have.firstOrNull { it.length() == bytes.size.toLong() && it.readBytes().contentEquals(bytes) }?.let { return Added(it.name, Got.SAME) }
                if (have.size >= MAX_FILES) return no("资料已经有 $MAX_FILES 份了，先删掉一些")
                val plain = nameFor(name, office) { false }; val names = have.map { it.name.lowercase() }.toSet()
                val dst = nameFor(name, office) { it.lowercase() in names }
                if (!t.renameTo(File(to, dst))) return no("没能存下来，看看手机空间够不够")
                Added(dst, if (dst == plain) Got.NEW else Got.RENAMED)
            }
        } catch (e: java.util.concurrent.CancellationException) { throw e } catch (e: Throwable) { no("读不了这个文件") } finally { tmp?.delete() }
    }

    fun delete(c: Context, agent: String, name: String) { File(dir(c, agent), name).takeIf { it.parentFile == dir(c, agent) }?.delete() }

    val OFFICE_EXT = setOf("docx", "xlsx", "pptx")
    const val MAX_UNZIP = 20L * 1024 * 1024

    private val ORDER_XML = setOf("xl/sharedStrings.xml", "xl/workbook.xml", "xl/_rels/workbook.xml.rels", "ppt/presentation.xml", "ppt/_rels/presentation.xml.rels")

    /** 从 Office 文件（zip）里抽文字。 */
    fun officeText(ext: String, bytes: ByteArray): String = try { officeTextRaw(ext, bytes) } catch (e: Exception) { "" }

    private fun officeTextRaw(ext: String, bytes: ByteArray): String {
        val entries = LinkedHashMap<String, String>()
        java.util.zip.ZipInputStream(bytes.inputStream()).use { z ->
            var e = z.nextEntry
            var total = 0L
            while (e != null) {
                val n = e.name
                val want = n == "word/document.xml" || n in ORDER_XML ||
                    Regex("xl/worksheets/sheet\\d+\\.xml").matches(n) || Regex("ppt/slides/slide\\d+\\.xml").matches(n)
                if (want) {
                    // 边读边累计：总量超过 20MB 就停（防压缩炸弹，不会先把整个条目读进内存）
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val k = z.read(buf)
                        if (k < 0) break
                        total += k
                        if (total > MAX_UNZIP) throw IllegalStateException("too big")
                        out.write(buf, 0, k)
                    }
                    entries[n] = String(out.toByteArray(), Charsets.UTF_8)
                }
                e = z.nextEntry
            }
        }
        return when (ext) {
            "docx" -> entries["word/document.xml"]?.let { app.fds.tools.files.DocText.docxText(it) } ?: ""
            "pptx" -> app.fds.tools.files.DocText.slides(entries.keys) { entries[it] }
                .mapIndexed { i, n -> "【第 " + (i + 1) + " 页】\n" + app.fds.tools.files.DocText.pptxSlideText(entries[n].orEmpty()) }.joinToString("\n\n")
            "xlsx" -> {
                val shared = entries["xl/sharedStrings.xml"]?.let { app.fds.tools.files.DocText.sharedStrings(it) } ?: emptyList()
                app.fds.tools.files.DocText.sheets(entries.keys) { entries[it] }
                    .map { (name, n) -> "【" + name + "】\n" + app.fds.tools.files.DocText.sheetText(entries[n].orEmpty(), shared, 5000) }.joinToString("\n\n")
            }
            else -> ""
        }
    }

    // ---- 纯逻辑（有测试） ----

    /** 按段落切成大约 500 字一块；太长的段落硬切。 */
    fun chunks(text: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        for (para in text.split(Regex("\\n\\s*\\n"))) {
            val p = para.trim()
            if (p.isEmpty()) continue
            if (cur.isNotEmpty() && cur.length + p.length > CHUNK) { out.add(cur.toString()); cur.clear() }
            if (p.length > CHUNK) { p.chunked(CHUNK).forEach { out.add(it) }; continue }
            if (cur.isNotEmpty()) cur.append("\n")
            cur.append(p)
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }

    /** 给每块打分：问题里的词（中文两字一组）在块里出现几个。返回得分最高的 n 块，至少命中 2 个词才算相关；同分的先来的在前。 */
    fun pick(query: String, blocks: List<Pair<String, String>>, n: Int = 3): List<Pair<String, String>> =
        Top(query, n).apply { for (b in blocks) offer(b.first, b.second) }.best()

    /** 一边读一边挑，手里只留最好的 n 块，不把整个资料库放进内存。 */
    internal class Top(query: String, private val n: Int = 3) {
        private val q = app.fds.core.ai.ToolSearch.terms(query)
        private val kept = ArrayList<Pair<Int, Pair<String, String>>>()
        /** 一个词都没有，什么都不用读。 */
        val idle get() = q.isEmpty()
        private fun hits(text: String): Int { val low = text.lowercase(); return q.count { low.contains(it) } }
        fun offer(name: String, block: String) {
            val k = hits(block); if (k < 2 || (kept.size >= n && k <= kept.last().first)) return
            kept.add(kept.indexOfFirst { it.first < k }.let { if (it < 0) kept.size else it }, k to (name to block)); if (kept.size > n) kept.removeAt(n)
        }
        /** 整份里命中的词都不够，就不用切块了。 */
        fun offerFile(name: String, text: String) { if (hits(text) >= 2) for (b in chunks(text)) offer(name, b) }
        fun best() = kept.map { it.second }
    }

    /** 这次任务该参考的几段：(文件名, 内容)。 */
    fun recall(c: Context, agent: String, task: String): List<Pair<String, String>> {
        val top = Top(task.take(2000)); if (top.idle) return emptyList()
        for (f in files(c, agent)) top.offerFile(f.name, try { f.readText() } catch (e: Throwable) { "" })
        return top.best()
    }
}
