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

    /** 加一份资料。返回 null 表示成功，否则是原因。 */
    fun add(c: Context, agent: String, uri: Uri, name: String): String? {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in TEXT_EXT && ext !in OFFICE_EXT) return "暂时只收文字文件（txt、md、csv、json、html 等）和 Word / Excel / PPT。PDF 可以先让 AI 转成 txt。"
        if (files(c, agent).size >= MAX_FILES) return "资料已经有 $MAX_FILES 份了，先删掉一些"
        return try {
            val bytes = c.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            if (bytes.size > MAX_FILE) return "单份最大 2MB，这份太大了，可以拆成几份"
            val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80)
            if (ext in OFFICE_EXT) {
                // 1.9.212：Word / Excel / PPT 抽出文字存成 .txt（原文件不存）
                val text = officeText(ext, bytes)
                if (text.isBlank()) return "这个文件里没读到文字"
                File(dir(c, agent), "$safe.txt").writeText(text)
            } else File(dir(c, agent), safe).writeBytes(bytes)
            null
        } catch (e: Throwable) { "读不了这个文件" }
    }

    fun delete(c: Context, agent: String, name: String) { File(dir(c, agent), name).takeIf { it.parentFile == dir(c, agent) }?.delete() }

    val OFFICE_EXT = setOf("docx", "xlsx", "pptx")
    const val MAX_UNZIP = 20L * 1024 * 1024

    /** 从 Office 文件（zip）里抽文字。 */
    fun officeText(ext: String, bytes: ByteArray): String = try { officeTextRaw(ext, bytes) } catch (e: Exception) { "" }

    private fun officeTextRaw(ext: String, bytes: ByteArray): String {
        val entries = LinkedHashMap<String, String>()
        java.util.zip.ZipInputStream(bytes.inputStream()).use { z ->
            var e = z.nextEntry
            var total = 0L
            while (e != null) {
                val n = e.name
                val want = n == "word/document.xml" || n == "xl/sharedStrings.xml" ||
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
        fun num(s: String) = Regex("(\\d+)\\.xml$").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return when (ext) {
            "docx" -> entries["word/document.xml"]?.let { app.fds.tools.files.DocText.docxText(it) } ?: ""
            "pptx" -> entries.filterKeys { it.startsWith("ppt/slides/") }.toSortedMap(compareBy { num(it) })
                .values.mapIndexed { i, x -> "【第 " + (i + 1) + " 页】\n" + app.fds.tools.files.DocText.pptxSlideText(x) }.joinToString("\n\n")
            "xlsx" -> {
                val shared = entries["xl/sharedStrings.xml"]?.let { app.fds.tools.files.DocText.sharedStrings(it) } ?: emptyList()
                entries.filterKeys { it.startsWith("xl/worksheets/") }.toSortedMap(compareBy { num(it) })
                    .values.mapIndexed { i, x -> "【表 " + (i + 1) + "】\n" + app.fds.tools.files.DocText.sheetText(x, shared, 5000) }.joinToString("\n\n")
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

    /** 给每块打分：问题里的词（中文两字一组）在块里出现几个。返回得分最高的 n 块，至少命中 2 个词才算相关。 */
    fun pick(query: String, blocks: List<Pair<String, String>>, n: Int = 3): List<Pair<String, String>> {
        val q = app.fds.core.ai.ToolSearch.terms(query)
        if (q.isEmpty()) return emptyList()
        return blocks.map { b -> b to q.count { b.second.lowercase().contains(it) } }
            .filter { it.second >= 2 }.sortedByDescending { it.second }.take(n).map { it.first }
    }

    /** 这次任务该参考的几段：(文件名, 内容)。 */
    fun recall(c: Context, agent: String, task: String): List<Pair<String, String>> {
        val blocks = files(c, agent).flatMap { f ->
            val t = try { f.readText() } catch (e: Throwable) { "" }
            chunks(t).map { f.name to it }
        }
        return pick(task.take(2000), blocks)
    }
}
