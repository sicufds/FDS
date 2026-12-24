package app.fds.core.ai

/**
 * 1.9.195：按一句话给工具打分（本地、不联网、不花钱）。
 * 中文按「两个字一组」切，英文按单词；名字里命中最值钱，工具 id 次之，说明里命中最少。
 */
object ToolSearch {
    fun terms(text: String): Set<String> {
        val out = HashSet<String>()
        val lower = text.lowercase()
        Regex("[a-z][a-z0-9_]{1,}").findAll(lower).forEach { out.add(it.value) }
        for (run in Regex("[\\u4e00-\\u9fa5]+").findAll(lower).map { it.value }) {
            if (run.length == 1) out.add(run)
            for (i in 0 until run.length - 1) out.add(run.substring(i, i + 2))
        }
        return out
    }

    /** tools = (id, 中文名, 说明)。返回得分最高的前 n 个 id（得分为 0 的不要）。 */
    fun rank(query: String, tools: List<Triple<String, String, String>>, n: Int): List<String> {
        val q = terms(query)
        if (q.isEmpty()) return emptyList()
        return tools.map { (id, name, desc) ->
            val nm = name.lowercase(); val i = id.lowercase().replace('.', ' ').replace('_', ' '); val d = desc.lowercase()
            id to q.sumOf { t -> (if (t in nm) 3 else 0) + (if (t in i) 2 else 0) + (if (t in d) 1 else 0) }
        }.filter { it.second > 0 }.sortedByDescending { it.second }.take(n).map { it.first }
    }
}
