package app.fds

/**
 * 把一长串日志按任务切开：每个任务一张卡片（用了多久、问了几次 AI、动手几次、失败几次、哪里可疑），
 * 看的时候先看小结；导出的时候带上小结和完整过程（排查问题要用）。纯逻辑，方便测试。
 */
object LogTasks {
    /** 日志里一条记录：时间 + 内容（内容可能有好几行）。 */
    class Entry(val stamp: String, val text: String) {
        override fun toString() = stamp + "  " + text
    }

    /** plugin：这是一次插件运行，值是它在日志里的名字；智能体的任务是空的。 */
    class Task(val title: String, val entries: List<Entry>, val parts: List<Task> = emptyList(), val plugin: String = "") {
        /** 闲聊（走了聊天快车道）还是干活 */
        val isChat: Boolean get() = parts.isNotEmpty() || entries.any { it.text.startsWith("聊天快车道") }
        /** 插件是哪个智能体启动的；用户自己运行的是空的。 */
        val by: String get() = if (plugin.isEmpty()) "" else entries.first().text.removePrefix("$PLUGIN_START「$plugin」").removePrefix("（").removeSuffix("）")
        private val closing: Entry? get() = entries.lastOrNull { it.text.startsWith("「$plugin」$PLUGIN_END") }
        val start: String get() = entries.firstOrNull()?.stamp ?: ""
        // 1.9.114：任务在「AI 回复 / 本次用量」那一行就结束了；后面外部连接的零散记录不算进用时（以前 24 秒的任务会显示 106 分钟）
        val end: String get() = (if (plugin.isNotEmpty()) closing ?: entries.lastOrNull() else entries.lastOrNull { it.text.startsWith("AI 回复：") || it.text.startsWith("本次用量") } ?: entries.lastOrNull())?.stamp ?: ""
        val seconds: Long get() = span(start, end)
        val asks: Int get() = entries.count { it.text.contains("次请求 AI：") || it.text.contains("次问 AI：") }
        val calls: Int get() = entries.count { it.text.contains("AI 请求：") }
        val fails: Int get() = entries.count { it.text.contains(" → 失败") || it.text.contains(" → 等待超时") || it.text.contains(" → 没等到") || it.text.contains(" → 已拒绝") }
        val approvals: Int get() = (entries.count { it.text.contains("等待批准：") || it.text.contains("等待你批准：") } - entries.count { it.text.startsWith("已自动同意") }).coerceAtLeast(0)
        val result: String get() = if (plugin.isNotEmpty()) closing?.text?.removePrefix("「$plugin」$PLUGIN_END")?.trim() ?: "" else entries.lastOrNull { it.text.startsWith("AI 回复：") }?.text?.removePrefix("AI 回复：")?.trim() ?: ""
        val usage: String get() = entries.lastOrNull { it.text.startsWith("本次用量") }?.text?.trim() ?: ""
    }

    private val stampRe = Regex("""^(\d{2}-\d{2} \d{2}:\d{2}:\d{2})  (.*)$""")
    private const val NEW_TASK = "—— 新任务："
    /** 一次插件运行的开头和结尾。中间每一行都以「插件名」开头，和同时在跑的任务混在一起也分得开。 */
    const val PLUGIN_START = "—— 插件任务："
    const val PLUGIN_END = "运行结果："

    /** 修一下粘在一起的行（“输出 5611-29 17:16:17  …”这种，前一条少了换行）。 */
    fun repair(text: String): String =
        text.replace(Regex("""(?<=[^\s])(\d{2}-\d{2} \d{2}:\d{2}:\d{2}  )"""), "\n$1")

    /** 按时间戳切成一条一条；没有时间戳的行算上一条的续行。 */
    fun entries(text: String): List<Entry> {
        val out = ArrayList<Entry>()
        var stamp = ""
        val sb = StringBuilder()
        fun flush() { if (stamp.isNotEmpty() || sb.isNotBlank()) out.add(Entry(stamp, sb.toString().trimEnd())); sb.setLength(0) }
        for (line in repair(text.replace("\r", "")).lines()) {
            val m = stampRe.find(line)
            if (m != null) {
                flush()
                stamp = m.groupValues[1]
                sb.append(m.groupValues[2])
            } else if (line.isNotEmpty() || sb.isNotEmpty()) {
                if (sb.isNotEmpty()) sb.append('\n')
                sb.append(line)
            }
        }
        flush()
        return out.filter { it.text.isNotBlank() }
    }

    private val pluginRe = Regex("^$PLUGIN_START「(.+)」(?:（[^（）]*启动）)?$")

    /** 按“—— 新任务：”切成一个个任务（最早的在前）。插件和智能体同时在跑，它的那几行单独成一个。 */
    fun split(text: String): List<Task> = split(entries(text))

    private fun split(list: List<Entry>): List<Task> {
        class Draft(val title: String, val plugin: String = "") { val entries = ArrayList<Entry>() }
        var cur = Draft("（任务开始前的记录）")
        val all = arrayListOf(cur)
        val plugins = HashMap<String, Draft>()
        for (e in list) {
            val run = pluginRe.find(e.text)?.groupValues?.get(1)
            val to = if (run != null) Draft("插件「$run」", run).also { all.add(it); plugins[run] = it }
                else if (e.text.startsWith(NEW_TASK)) Draft(e.text.removePrefix(NEW_TASK).lineSequence().first().trim()).also { all.add(it); cur = it }
                else plugins.entries.filter { e.text.startsWith("「" + it.key + "」") }.maxByOrNull { it.key.length }?.value ?: cur
            to.entries.add(e)
        }
        return all.filter { it.entries.isNotEmpty() }.map { Task(it.title, it.entries, plugin = it.plugin) }
    }

    /**
     * 1.9.85：连着的几句闲聊合成一条「闲聊」日志（中间只要做了一件事就断开），不再一句一条。tasks 按时间从早到晚。
     */
    fun grouped(tasks: List<Task>): List<Task> {
        val out = ArrayList<Task>()
        var run = ArrayList<Task>()
        fun flush() {
            if (run.size == 1) out.add(run[0])
            else if (run.size > 1) out.add(Task("对话 " + run.size + " 句：" + run.first().title.take(20) + "…", run.flatMap { it.entries }, run.toList()))
            run = ArrayList()
        }
        for (t in tasks) if (t.isChat) run.add(t) else { flush(); out.add(t) }
        flush()
        return out
    }

    /** 1.9.9：删掉一个任务的日志，返回剩下的日志全文（按开始时间 + 标题认人）。 */
    fun without(text: String, start: String, title: String): String {
        val all = entries(text)
        val gone = split(all).filter { it.start == start && it.title == title }.flatMap { it.entries }.toSet()
        return all.filter { it !in gone }.joinToString("") { e -> (if (e.stamp.isEmpty()) e.text else e.stamp + "  " + e.text) + "\n" }
    }

    /** 两个“MM-dd HH:mm:ss”之间隔了多少秒（按真实的月份天数算。日志不写年份，十二月到一月算跨年）。 */
    fun span(a: String, b: String): Long {
        fun part(s: String) = Regex("""(\d{2})-(\d{2}) (\d{2}):(\d{2}):(\d{2})""").find(s)?.groupValues?.drop(1)?.map { it.toInt() }
        val x = part(a) ?: return 0; val y = part(b) ?: return 0
        val now = java.time.Year.now().value; val year = if (listOf(x, y).any { it[0] == 2 && it[1] == 29 } && !java.time.Year.isLeap(now.toLong())) 2024 else now
        fun at(p: List<Int>, y: Int) = try { java.time.LocalDateTime.of(y, p[0], p[1], p[2], p[3], p[4]) } catch (_: java.time.DateTimeException) { null }
        val from = at(x, if (x[0] == 12 && y[0] == 1) year - 1 else year) ?: return 0
        return java.time.Duration.between(from, at(y, year) ?: return 0).seconds.coerceAtLeast(0)
    }

    fun duration(s: Long): String = if (s < 60) "$s 秒" else (s / 60).toString() + " 分 " + (s % 60) + " 秒"

    /** 面向普通用户的结果摘要：不在列表直接展示工具返回的 JSON；原始结果仍保留在详情和导出。 */
    fun userPreview(result: String): String {
        if (result.isBlank()) return ""
        val visible = result.lineSequence().takeWhile { raw ->
            val line = raw.trim()
            !line.startsWith("执行结果：") && !line.startsWith("执行结果:") &&
                !line.startsWith("{\"") && !line.startsWith("[{\"")
        }.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
        return visible.take(160).ifBlank { "结果包含技术详情，展开查看" }
    }

    enum class Outcome(val word: String) { DONE("已完成"), STOPPED("已停止"), FAILED("未成功"), OPEN("未完成") }

    /** 结果只按日志里写的判断：有回复算完成，停止、连不上、超限各归各的，没有回复就是没做完。 */
    fun outcome(t: Task): Outcome = t.result.let { r -> when {
        r.isBlank() -> Outcome.OPEN
        t.plugin.isNotEmpty() -> if (r.startsWith("已停止")) Outcome.STOPPED else if (r.startsWith("插件运行完成")) Outcome.DONE else Outcome.FAILED
        r == "已停止" -> Outcome.STOPPED
        failureHelp(r, null) != null -> Outcome.FAILED
        else -> Outcome.DONE
    } }

    /** 这个任务主要用了哪类工具，决定列表里的图标：file、web、app、time、code、image，看不出来是空的。 */
    fun kind(t: Task): String {
        if (t.plugin.isNotEmpty()) return "plugin"
        val n = LinkedHashMap<String, Int>()
        for (e in t.entries) { val at = e.text.indexOf("AI 请求："); if (at < 0) continue
            val id = e.text.substring(at + 6).trim().takeWhile { it.isLetterOrDigit() || it == '.' || it == '_' }
            val k = when (id.substringBefore('.')) {
                "file", "files", "fs", "doc", "ws", "inbox", "xlsx", "docx" -> "file"; "web", "net" -> "web"; "screen", "apps", "app", "gesture", "phone" -> "app"
                "calendar", "alarm", "timer", "schedule" -> "time"; "code", "gh", "compute", "python" -> "code"; "image", "tex", "vision", "img" -> "image"; else -> "" }
            if (k.isNotEmpty()) n.merge(k, 1, Int::plus) }
        return n.maxByOrNull { it.value }?.key.orEmpty()
    }

    /** 一行小结。 */
    fun summary(t: Task): String = listOfNotNull(
        "用时 " + duration(t.seconds),
        if (t.plugin.isEmpty()) "AI 请求 " + t.asks + " 次" else null,
        if (t.calls > 0) "操作 " + t.calls + " 次" else null,
        if (t.fails > 0) "失败 " + t.fails + " 次" else null,
        if (t.approvals > 0) "等待确认 " + t.approvals + " 次" else null
    ).joinToString(" · ")

    /** 用大白话指出可疑的地方（不问 AI，只看日志里的规律）。 */
    fun hints(t: Task): List<String> {
        // 插件反复做同一件事是正常的
        if (t.plugin.isNotEmpty()) return emptyList()
        val out = ArrayList<String>()
        val reqs = t.entries.filter { it.text.contains("AI 请求：") }.map { it.text.substringAfter("AI 请求：").trim() }
        reqs.groupingBy { it }.eachCount().filter { it.value >= 3 && !it.key.startsWith("screen.read") && !it.key.startsWith("screen.elements") && !it.key.startsWith("screen.wait") }
            .entries.sortedByDescending { it.value }.take(3)
            .forEach { out.add("同一操作执行 " + it.value + " 次：" + it.key.take(60)) }
        val failTexts = t.entries.filter { it.text.contains(" → 失败") }.map { it.text.substringAfter(" → 失败").trim() }
        failTexts.groupingBy { it }.eachCount().filter { it.value >= 2 }.entries.sortedByDescending { it.value }.take(2)
            .forEach { out.add("相同失败出现 " + it.value + " 次：" + it.key.take(60)) }
        if (t.asks >= 40) out.add("AI 请求 " + t.asks + " 次，执行路径可能不够直接")
        if (t.entries.any { it.text.startsWith("［提问官］") } || t.entries.any { it.text.startsWith("AI 议会") }) out.add("本次使用了方案或议会，前期耗时和用量较高")
        if (t.result == "已停止") out.add("任务被停止，未正常完成")
        else if (t.result.startsWith("连接 AI 失败")) out.add("无法连接 AI")
        else if (t.result.startsWith("任务跑了太久") || t.result.startsWith("已达到最大步数")) out.add("已达到时间或步数上限")
        return out
    }

    /** 导出一个任务：小结 + 可疑的地方 + 完整过程。 */
    fun export(t: Task, appVersion: String = ""): String = buildString {
        append(if (t.isChat) "FDS 闲聊日志" else if (t.plugin.isNotEmpty()) "FDS 插件运行记录" else "FDS 任务日志").append(if (appVersion.isNotEmpty()) "（v$appVersion）" else "").append('\n')
        append("任务：").append(t.title).append('\n')
        append("时间：").append(t.start).append(" → ").append(t.end).append('\n')
        append("小结：").append(summary(t)).append('\n')
        if (t.result.isNotEmpty()) append("结果：").append(t.result.take(300)).append('\n')
        if (t.usage.isNotEmpty()) append(t.usage).append('\n')
        val h = hints(t)
        if (h.isNotEmpty()) { append("待核查事项：\n"); h.forEach { append("  · ").append(it).append('\n') } }
        append("\n—— 详细过程 ——\n")
        t.entries.forEach { append(it.toString()).append('\n') }
    }
}
