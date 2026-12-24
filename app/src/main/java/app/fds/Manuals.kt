package app.fds

import java.util.concurrent.ConcurrentHashMap

/**
 * 1.9.113：动态上下文。提示词里用不到的细则只留一行目录；AI 第一次调用相关工具时，
 * FDS 把这段细则的全文附在那次工具结果后面（每个任务只附一次）。不用多问一次 AI。
 *
 * 触发写法："file.read" = 工具 id 以它开头；"file.|收集箱" = 工具 id 以 file. 开头且参数里有「收集箱」。
 */
object Manuals {
    class M(val title: String, val full: String, val triggers: List<String>)

    private val all = ConcurrentHashMap<String, M>()

    fun put(title: String, full: String, triggers: List<String>) {
        if (full.isNotBlank()) all[title] = M(title, full, triggers)
    }

    fun hits(m: M, toolId: String, args: String): Boolean = m.triggers.any { t ->
        val tool = t.substringBefore('|')
        val word = if (t.contains('|')) t.substringAfter('|') else ""
        toolId.startsWith(tool) && (word.isEmpty() || args.contains(word))
    }

    /**
     * 这次工具调用要附上的细则：触发了、这个任务里还没给过、提示词里也没有全文的。
     * shown 由调用方每个任务新建一个。
     */
    fun forTool(toolId: String, args: String, shown: MutableSet<String>, systemPrompt: String): String {
        val out = StringBuilder()
        for (m in all.values) {
            if (m.title in shown) continue
            if (systemPrompt.contains("【" + m.title)) { shown.add(m.title); continue }
            if (!hits(m, toolId, args)) continue
            shown.add(m.title)
            out.append("\n【细则·").append(m.title).append("】（第一次用到相关工具，请照做）").append(m.full.trim()).append('\n')
        }
        return out.toString()
    }

    fun count(): Int = all.size
}
