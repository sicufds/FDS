package app.fds.tools.files

/** 从 Word / Excel / PowerPoint 的 XML 里抽出文字，纯逻辑（不依赖 Android），方便测试。 */
object DocText {
    private val TAGS = Regex("<[^>]+>")

    fun unescape(s: String): String = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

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
        Regex("(?s)<si>(.*?)</si>").findAll(xml).map { m ->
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
