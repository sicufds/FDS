package app.fds.tools.files

/** 从 Word / Excel / PowerPoint 的 XML 里抽出文字，纯逻辑（不依赖 Android），方便测试。 */
object DocText {
    private val TAGS = Regex("<[^>]+>")

    fun unescape(s: String): String = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

    private val GBK = java.nio.charset.Charset.forName("GB18030")

    /** 文字文件的内容。先按 UTF-8 认；对不上的多半是中文 Windows 存的旧文件（GBK），以前读出来全是乱码。 */
    fun decode(bytes: ByteArray): String {
        fun at(i: Int) = bytes.getOrElse(i) { 0 }.toInt() and 0xFF
        if (at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF) return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        val dec = Charsets.UTF_8.newDecoder()   // 默认就是遇到不合规的字节就停
        val src = java.nio.ByteBuffer.wrap(bytes); val out = java.nio.CharBuffer.allocate(bytes.size + 1)
        // 只读了文件开头一段时，最后一个字可能被切断，不算不合规
        if (!dec.decode(src, out, false).isError) { out.flip(); return out.toString() }
        // 只坏了个别字节的 UTF-8 文件仍按 UTF-8 读；中文字大多认不出来才是 GBK
        val u = String(bytes, Charsets.UTF_8)
        return if (u.count { it == '\uFFFD' } * 4 > u.count { it > '\u007F' }) String(bytes, GBK) else u
    }

    private fun attr(tag: String, name: String): String? = Regex("(?:^|\\s)" + name + "\\s*=\\s*[\"']([^\"']*)[\"']").find(tag)?.groupValues?.get(1)

    /** 关系表：编号 → 文件在压缩包里的位置。 */
    private fun links(rels: String?, base: String): Map<String, String> = Regex("<Relationship\\b([^>]*)>").findAll(rels.orEmpty()).mapNotNull { m ->
        val id = attr(m.groupValues[1], "Id"); val to = attr(m.groupValues[1], "Target")
        if (id == null || to == null) null else id to (if (to.startsWith("/")) to.drop(1) else base + to)
    }.toMap()

    private fun byNumber(names: Collection<String>, dir: String): List<String> = names.filter { Regex(Regex.escape(dir) + "\\d+\\.xml").matches(it) }
        .sortedBy { it.removePrefix(dir).removeSuffix(".xml").toIntOrNull() ?: 0 }

    /** Excel 的每张表：名字和文件，按用户看到的顺序。文件编号和顺序无关：拖动过、删过表以后，按编号会张冠李戴。 */
    fun sheets(names: Collection<String>, read: (String) -> String?): List<Pair<String, String>> {
        val at = links(read("xl/_rels/workbook.xml.rels"), "xl/")
        val list = Regex("<(?:\\w+:)?sheet\\b([^>]*)>").findAll(read("xl/workbook.xml").orEmpty()).mapNotNull { m ->
            val f = at[attr(m.groupValues[1], "\\w+:id")]
            if (f == null || f !in names) null else unescape(attr(m.groupValues[1], "name").orEmpty()) to f
        }.toList()
        return list.ifEmpty { byNumber(names, "xl/worksheets/sheet").mapIndexed { i, n -> "表 " + (i + 1) to n } }
    }

    /** PPT 的每一页，按放映的顺序。 */
    fun slides(names: Collection<String>, read: (String) -> String?): List<String> {
        val at = links(read("ppt/_rels/presentation.xml.rels"), "ppt/")
        val list = Regex("<p:sldId\\b([^>]*)>").findAll(read("ppt/presentation.xml").orEmpty()).mapNotNull { m -> at[attr(m.groupValues[1], "r:id")]?.takeIf { it in names } }.toList()
        return list.ifEmpty { byNumber(names, "ppt/slides/slide") }
    }

    fun docxText(xml: String): String {
        var s = xml.replace(Regex("<w:tab\\s*/>"), "\t").replace(Regex("<w:br\\s*/>"), "\n").replace("</w:p>", "\n")
        s = s.replace(TAGS, "")
        return unescape(s).replace(Regex("\n{3,}"), "\n\n").trim()
    }

    fun pptxSlideText(xml: String): String {
        val s = xml.replace("</a:p>", "\n").replace(TAGS, "")
        return unescape(s).replace(Regex("\n{3,}"), "\n\n").trim()
    }

    fun sharedStrings(xml: String): List<String> =
        // 空的一项写成 <si/>，漏掉它后面的字就全错一格
        Regex("(?s)<si\\s*/>|<si\\b[^>]*>(.*?)</si>").findAll(xml).map { m ->
            unescape(m.groupValues[1].replace(Regex("(?s)<rPh.*?</rPh>"), "").replace(TAGS, ""))
        }.toList()

    private fun colIndex(ref: String): Int {
        var n = 0
        for (ch in ref) {
            if (ch in 'A'..'Z') n = n * 26 + (ch - 'A' + 1) else break
        }
        return n - 1
    }

    /** 一张工作表变成一行一行的文字，格子之间用制表符隔开。 */
    fun sheetText(xml: String, shared: List<String>, maxRows: Int = 100_000): String {
        val cell = Regex("(?s)<c\\b([^>]*?)(?:/>|>(.*?)</c>)")
        val out = StringBuilder()
        var rows = 0
        for (r in Regex("(?s)<row[^>]*>(.*?)</row>").findAll(xml)) {
            if (rows++ >= maxRows) break
            val cols = ArrayList<String>()
            for (c in cell.findAll(r.groupValues[1])) {
                val attrs = c.groupValues[1]
                val body = c.groupValues[2]
                val ref = Regex("r=\"([A-Z]+)\\d+\"").find(attrs)?.groupValues?.get(1) ?: ""
                val type = Regex("t=\"([a-zA-Z]+)\"").find(attrs)?.groupValues?.get(1) ?: ""
                val v = Regex("(?s)<v>(.*?)</v>").find(body)?.groupValues?.get(1) ?: ""
                val text = when (type) {
                    "s" -> shared.getOrNull(v.trim().toIntOrNull() ?: -1) ?: ""
                    "inlineStr" -> unescape(body.replace(TAGS, ""))
                    else -> unescape(v)
                }
                val idx = if (ref.isEmpty()) cols.size else colIndex(ref)
                while (cols.size < idx) cols.add("")
                cols.add(text.replace('\t', ' ').replace('\n', ' '))
            }
            out.append(cols.joinToString("\t").trimEnd('\t')).append('\n')
        }
        return out.toString().trimEnd()
    }

    /** 搜关键词：返回最多 [max] 段，每段前后各 [around] 个字，带上它在全文里的位置。 */
    fun snippets(text: String, query: String, around: Int = 120, max: Int = 8): List<Pair<Int, String>> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val res = ArrayList<Pair<Int, String>>()
        var from = 0
        var lastEnd = -1
        while (res.size < max) {
            val i = text.indexOf(q, from, ignoreCase = true)
            if (i < 0) break
            if (i < lastEnd) { from = i + q.length; continue }
            val a = maxOf(0, i - around)
            val b = minOf(text.length, i + q.length + around)
            res.add(i to text.substring(a, b))
            lastEnd = b
            from = b
        }
        return res
    }
}
