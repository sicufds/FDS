package app.fds.core.command

/** 命令写错了。message 直接给 AI 看，要写明错在哪、该怎么写。 */
class CommandError(message: String) : Exception(message)

/**
 * 把一段文字拆成一条条命令。写法和 shell 相同：空格分隔、引号、反斜杠、&&、换行、<<EOF 多行内容。
 * 只拆字，不做任何替换：没有变量、没有管道、没有重定向，遇到就报错，不当成普通文字放过去。
 */
object CommandLine {
    /** quoted：整个词都在引号里，* 和 ? 按原样，不当通配符。 */
    class Word(val text: String, val quoted: Boolean)
    class Line(val words: List<Word>, val body: String?)

    const val MAX_LINES = 20
    const val MAX_CHARS = 200_000

    fun split(raw: String): List<Line> {
        if (raw.length > MAX_CHARS) throw CommandError("命令太长（超过 $MAX_CHARS 字）。大文件分几次写。")
        val s = raw.replace("\r\n", "\n"); val out = ArrayList<Line>(); var words = ArrayList<Word>(); var body: String? = null
        val cur = StringBuilder(); var has = false; var bare = false; var i = 0
        // 等着换行后读正文的结束标记
        var end: String? = null
        fun word() { if (has) words.add(Word(cur.toString(), !bare)); cur.clear(); has = false; bare = false }
        fun line() { word(); if (words.isNotEmpty()) out.add(Line(words, body)); words = ArrayList(); body = null
            if (out.size > MAX_LINES) throw CommandError("一次最多 $MAX_LINES 条命令，请分几次发。") }
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\n' -> {
                    word()
                    val mark = end
                    if (mark != null) {
                        val lines = s.substring(i + 1).split('\n'); val at = lines.indexOfFirst { it.trim() == mark }
                        if (at < 0) throw CommandError("多行内容没有结束：最后要单独一行写 $mark。")
                        body = lines.take(at).joinToString("") { it + "\n" }
                        i += 1 + lines.take(at + 1).sumOf { it.length + 1 }; end = null
                        line(); continue
                    }
                    line(); i++
                }
                c == ' ' || c == '\t' || c == '\u3000' -> { word(); i++ }
                c == '#' && !has && words.isEmpty() -> { while (i < s.length && s[i] != '\n') i++ }
                c == '\\' && i + 1 < s.length -> { if (s[i + 1] != '\n') { cur.append(s[i + 1]); has = true }; i += 2 }
                c == '\'' || c == '"' -> {
                    var j = i + 1
                    while (true) {
                        if (j >= s.length) throw CommandError("引号没有配对：从 ${s.substring(i, minOf(s.length, i + 20))} 开始的 $c 缺少另一半。")
                        val d = s[j]
                        if (d == c) break
                        if (c == '"' && d == '\\' && j + 1 < s.length && s[j + 1] in "\"\\$`") { cur.append(s[j + 1]); j += 2; continue }
                        cur.append(d); j++
                    }
                    has = true; i = j + 1
                }
                s.startsWith("&&", i) -> { if (end != null) throw CommandError("带 << 的命令后面不能接 &&，请另起一行。"); line(); i += 2 }
                s.startsWith("<<", i) && !has -> {
                    var j = i + 2; if (j < s.length && s[j] == '-') j++
                    while (j < s.length && s[j] == ' ') j++
                    val m = Regex("""(['"]?)(\w+)\1""").matchAt(s, j) ?: throw CommandError("<< 后面要写结束标记，例如 <<'EOF'。")
                    if (end != null) throw CommandError("一条命令只能有一段多行内容。")
                    end = m.groupValues[2]; i = m.range.last + 1
                }
                c == '|' -> throw CommandError("不支持管道 |。每条命令单独写，用 && 或换行连接。")
                c == '>' || c == '<' -> throw CommandError("不支持重定向 $c。要写文件用：fds file write <路径> <<'EOF'")
                c == ';' || c == '&' -> throw CommandError("用 && 或换行连接多条命令，前一条失败后面就不执行。文字里有 $c 时加引号。")
                c == '`' || s.startsWith("$(", i) -> throw CommandError("不支持命令替换。先执行一条，看到结果再写下一条。")
                else -> { cur.append(c); has = true; bare = true; i++ }
            }
        }
        if (end != null) throw CommandError("多行内容没有结束：<< 后面换行写内容，最后单独一行写 $end。")
        line()
        return out
    }
}
