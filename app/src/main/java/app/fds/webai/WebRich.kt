package app.fds.webai

/**
 * 网页版回复的两种来源：
 * - 页面文字：排版干净，但长代码框只有看得到的几十行；
 * - 服务方原文：代码完整，但夹着网站自己的排版标记（<grid>、<box>、{#each}…）。
 * 做法：以页面文字为准，只把里面被截断的代码换成原文里完整的代码。
 */
object WebRich {
    private val TAG = Regex("""</?(grid|grid-item|caption|card|stat|metric|row|column|cols|col|box|icon)(\s[^<>]*)?/?>""")
    private val FENCE = Regex("```[^\n]*\n([\\s\\S]*?)\n```")

    /** 原文里的完整代码块（不含 ``` 那两行）。 */
    fun codeBlocks(api: String): List<String> = FENCE.findAll(api).map { it.groupValues[1] }.filter { it.isNotBlank() }.toList()

    /** 把页面文字里被截断的代码补全；其他地方一字不动。 */
    private val CALLS = listOf("tool_call", "fds_plan")

    /**
     * 1.9.130：工具调用写在普通段落里时，网页会把连续的空格合成一个，脚本的缩进就坏了（IndentationError）。
     * 原文里有同样的调用就用原文的那一段。
     */
    private fun mergeCalls(dom: String, api: String): String {
        var out = dom
        for (tag in CALLS) {
            val re = Regex("<$tag[\\s\\S]*?</$tag>")
            val raws = re.findAll(api).map { it.value }.toList()
            if (raws.isEmpty()) continue
            val doms = re.findAll(out).toList()
            if (doms.size != raws.size) continue
            val sb = StringBuilder(); var last = 0
            for ((i, m) in doms.withIndex()) { sb.append(out, last, m.range.first).append(raws[i]); last = m.range.last + 1 }
            sb.append(out.substring(last))
            out = sb.toString()
        }
        return out
    }

    fun merge(dom: String, api: String): String {
        var out = mergeCalls(dom, api)
        for (block in codeBlocks(api)) {
            val lines = block.split("\n")
            val first = lines.firstOrNull { it.isNotBlank() } ?: continue
            val domLines = out.split("\n").toMutableList()
            val offset = lines.indexOf(first)
            fun matched(start: Int): Int {
                var k = 0
                while (start + k < domLines.size && offset + k < lines.size && domLines[start + k].trimEnd() == lines[offset + k].trimEnd()) k++
                return k
            }
            // 页面上可能有好几段以同一行开头的代码：取逐行对上最多的那一段
            val starts = domLines.indices.filter { domLines[it].trimEnd() == first.trimEnd() }
            if (starts.isEmpty()) continue
            val start = starts.maxByOrNull { matched(it) } ?: continue
            val k = matched(start)
            if (offset + k >= lines.size) continue // 已经完整
            if (k < 5) continue // 对上的太少，可能是另一段代码，不动
            val replaced = domLines.subList(0, start) + lines.drop(offset) + domLines.subList(start + k, domLines.size)
            out = replaced.joinToString("\n")
        }
        return out
    }

    fun strip(text: String): String {
        if (!TAG.containsMatchIn(text)) return text
        val out = StringBuilder()
        var inFence = false
        var inCall = false
        for (line in text.split("\n")) {
            val t = line.trimStart()
            if (t.startsWith("```")) { inFence = !inFence; out.append(line).append('\n'); continue }
            if (t.contains("<tool_call")) inCall = true
            if (inFence || inCall) {
                out.append(line).append('\n')
                if (t.contains("</tool_call>")) inCall = false
                continue
            }
            val cleaned = TAG.replace(line, "")
            if (cleaned.isBlank() && line.isNotBlank()) continue
            out.append(cleaned).append('\n')
        }
        return out.toString().trimEnd('\n').replace(Regex("\n{3,}"), "\n\n")
    }
}
