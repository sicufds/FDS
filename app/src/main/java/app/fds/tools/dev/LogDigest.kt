package app.fds.tools.dev

/** 从很长的 CI 日志里挑出真正有用的报错行（纯逻辑，方便单元测试）。 */
object LogDigest {
    private val STAMP = Regex("""^\d{4}-\d\d-\d\dT[\d:.]+Z ?""")
    private val ANSI = Regex("""\u001B\[[0-9;]*[A-Za-z]""")
    private val KEY = Regex("""(^e: |\berror:|^Error:|What went wrong|FAILED|Exception|##\[error]|Caused by|Unresolved reference|expected:|AssertionError|Process completed with exit code)""")

    fun clean(line: String): String = ANSI.replace(STAMP.replace(line, ""), "").trimEnd()

    fun extract(text: String, maxChars: Int = 8000): String {
        val lines = text.lines().map { clean(it) }
        val keep = LinkedHashSet<Int>()
        for ((i, l) in lines.withIndex()) {
            if (l.isBlank() || !KEY.containsMatchIn(l)) continue
            keep.add(i)
            val extra = if (l.contains("What went wrong")) 4 else 1
            for (j in i + 1..minOf(lines.size - 1, i + extra)) keep.add(j)
        }
        val picked = if (keep.isEmpty()) lines.filter { it.isNotBlank() }.takeLast(40)
        else keep.sorted().map { lines[it] }.filter { it.isNotBlank() }.distinct()
        val sb = StringBuilder()
        for (l in picked) {
            if (sb.length + l.length > maxChars) { sb.append("…（后面还有）"); break }
            sb.append(l).append('\n')
        }
        return sb.toString().trimEnd()
    }
}
