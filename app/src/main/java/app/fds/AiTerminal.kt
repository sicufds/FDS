package app.fds

/**
 * AI 终端的数据：AI 每一步真实的调用过程（问了 AI 什么、AI 说了什么、调了哪个工具、带什么参数、拿到什么结果）。
 * 用户只能看、能复制，不能改。只存在内存里，不额外调用 AI、不花 token。
 * 纯 Kotlin，不碰 Android，方便测试。
 */
object AiTerminal {
    class Line(val time: Long, val kind: String, val who: String, val text: String)

    /** kind → 行首标记。 */
    val TAGS = linkedMapOf(
        "task" to "══",
        "sys" to " ·",
        "ask" to "→AI",
        "ai" to "AI>",
        "call" to "  $",
        "ok" to "  <",
        "err" to "  !",
        "wait" to "  ?",
        "user" to "你>",
        "done" to "✓✓"
    )

    const val KEEP = 800
    const val MAX_TEXT = 6000 /* 1.9.192：脚本、计划全文要看得到 */
    private val lock = Any()
    private val lines = ArrayList<Line>()

    /** 每加一行 +1，界面看到变了才重画。 */
    @Volatile var version = 0
        private set

    fun add(kind: String, text: String, who: String = "", now: Long = System.currentTimeMillis()) {
        val t = text.trim()
        if (t.isEmpty()) return
        synchronized(lock) {
            lines.add(Line(now, if (kind in TAGS) kind else "sys", who.take(20), if (t.length > MAX_TEXT) t.take(MAX_TEXT) + "…（后面还有 " + (t.length - MAX_TEXT) + " 字）" else t))
            while (lines.size > KEEP) lines.removeAt(0)
            version++
        }
        // 1.9.141：同时写进手机本地的终端日志（保留 7 天），重启后也能查
        try { sink?.invoke(lines.last()) } catch (e: Throwable) { }
    }

    /** 外部 AI 正在用的工具：工具和名字 → 开始时间。结束就移走。 */
    private val remote = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile private var remoteLast: Pair<String, Long>? = null

    fun remoteBegin(id: String, who: String, now: Long = System.currentTimeMillis()) { remote["$id|$who"] = now; remoteLast = who to now }
    fun remoteOpen(id: String, who: String) = remote.containsKey("$id|$who")
    /** 返回用了多少毫秒；没有开始过返回空。 */
    fun remoteEnd(id: String, who: String, now: Long = System.currentTimeMillis()): Long? = remote.remove("$id|$who")?.let { remoteLast = who to now; now - it }

    /** 哪个外部 AI 正在操作手机。两步之间它要想一会，所以最近一分钟内用过也算。 */
    fun remoteName(now: Long = System.currentTimeMillis()): String? {
        val busy = remote.entries.filter { now - it.value < 5 * 60_000L }.maxByOrNull { it.value }?.key?.substringAfterLast('|')
        return busy ?: remoteLast?.takeIf { now - it.second < 60_000L }?.first
    }

    /** 持久化钩子（FdsApp 里设置）。 */
    @Volatile var sink: ((Line) -> Unit)? = null

    /**
     * 任务进度事件（AgentRunner 的 onEvent）。工具调用和结果 AgentLoop 已经直接记了更全的，
     * 这里只补记别的（团队分工、议会、配方、重试、用量……）。
     */
    fun event(line: String) {
        if (skipEvent(line)) return
        add("sys", line)
    }

    fun skipEvent(line: String): Boolean =
        line.startsWith("AI 请求：") || line.startsWith("等待你批准：") || line.startsWith("脚本第 ") ||
            line.startsWith("收到你的补充：") || (line.contains(" → ") && !line.startsWith("AI "))

    fun clear() = synchronized(lock) { lines.clear(); version++ }

    /** 这次任务从什么时候开始（做完时的小结用）。 */
    @Volatile var runStart = 0L
        private set

    fun beginRun(now: Long = System.currentTimeMillis()) { runStart = now }

    /** 从 since 开始：问了 AI 几次、用了几次工具、一共多久（到最后一行）。 */
    fun stats(since: Long = runStart): Triple<Int, Int, Long> {
        val ls = all().filter { it.time >= since }
        if (ls.isEmpty() || since <= 0L) return Triple(0, 0, 0L)
        return Triple(ls.count { it.kind == "ask" }, ls.count { it.kind == "call" }, ls.last().time - since)
    }

    fun all(): List<Line> = synchronized(lock) { lines.toList() }

    fun clock(t: Long): String {
        val c = java.util.Calendar.getInstance().apply { timeInMillis = t }
        return String.format(java.util.Locale.US, "%02d:%02d:%02d", c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE), c.get(java.util.Calendar.SECOND))
    }

    fun format(l: Line): String =
        clock(l.time) + " " + (TAGS[l.kind] ?: " ·") + " " + (if (l.who.isNotEmpty()) "[" + l.who + "] " else "") + l.text

    /** 整段复制用。 */
    fun dump(): String = all().joinToString("\n") { format(it) }
}
