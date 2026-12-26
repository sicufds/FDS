package app.fds

/**
 * 正在做的这一步算在谁头上（主体编号）。由任务循环和 Core 设置，工具参数改不了。
 * 改动记录靠它分清是谁改的：只看时间的话，插件和别的 AI 同时在写的文件会算到正在聊天的智能体头上。
 */
object Doer {
    private val who = ThreadLocal<String?>()
    val now: String? get() = who.get()
    fun <T> run(id: String?, block: () -> T): T {
        val old = who.get(); if (id == null) who.remove() else who.set(id)
        try { return block() } finally { if (old == null) who.remove() else who.set(old) }
    }
}
