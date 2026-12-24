package app.fds

import android.content.Context

/**
 * 「以后此 AI 用这个工具默认允许」：用户在授权弹窗里打勾后记住，下次不再问。
 * 按「谁」+「哪个工具」记。FDS 标为必须每次确认的工具（approval=ALWAYS）、铁律拦截项不走这里。
 * 用户可在 AI 权限页逐条取消或全部清空。
 */
object AgentGrants {
    private const val KEY = "agent_grants"
    data class Grant(val agent: String, val tool: String, val since: Long)

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    @Synchronized fun all(c: Context): List<Grant> =
        (prefs(c).getStringSet(KEY, emptySet()) ?: emptySet()).mapNotNull { line ->
            val p = line.split('\u0001')
            if (p.size == 3) Grant(p[0], p[1], p[2].toLongOrNull() ?: 0L) else null
        }.sortedByDescending { it.since }

    fun has(c: Context, agent: String, tool: String) = all(c).any { it.agent == agent && it.tool == tool }

    @Synchronized fun add(c: Context, agent: String, tool: String) {
        if (has(c, agent, tool)) return
        val set = (prefs(c).getStringSet(KEY, emptySet()) ?: emptySet()).toMutableSet()
        set.add(listOf(agent, tool, System.currentTimeMillis().toString()).joinToString("\u0001"))
        prefs(c).edit().putStringSet(KEY, set).apply()
    }

    @Synchronized fun remove(c: Context, agent: String, tool: String) {
        val set = (prefs(c).getStringSet(KEY, emptySet()) ?: emptySet())
            .filterNot { it.startsWith(agent + "\u0001" + tool + "\u0001") }.toSet()
        prefs(c).edit().putStringSet(KEY, set).apply()
    }

    /**
     * 1.9.280 以前按「名字 #前四位」记。只有恰好一个现存配对对得上、且授权晚于配对时，才换成完整身份；其余不再有效。
     * connections：完整编号 → 配对时间。
     */
    @Synchronized fun adopt(c: Context, connections: Map<String, Long>) {
        for (g in all(c)) {
            val tag = Regex(" #([^ #]{4})$").find(g.agent)?.groupValues?.get(1) ?: continue
            val id = connections.keys.filter { it.startsWith(tag) }.singleOrNull() ?: continue
            if (g.since < (connections[id] ?: continue)) continue
            if (!has(c, "ext:$id", g.tool)) add(c, "ext:$id", g.tool)
            remove(c, g.agent, g.tool)
        }
    }

    fun clear(c: Context) { prefs(c).edit().remove(KEY).apply() }
}
