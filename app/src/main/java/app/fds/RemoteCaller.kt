package app.fds

/**
 * 1.9.192：这次工具调用是不是外部 AI（经中转/MCP）发来的。
 * 以前按「手机里的 AI 在不在跑」来猜：你和手机里的 AI 聊天时，外部 AI 用的工具会被记成手机里的 AI 做的。
 * 现在由中转入口在提交时标记（同一线程），不再猜。
 */
object RemoteCaller {
    private val flag = ThreadLocal<Boolean>()
    private val name = ThreadLocal<String?>()
    val active: Boolean get() = flag.get() == true
    /** 1.9.253：发起调用的外部 AI 名字（如 Claude #1a2b），弹窗里用。 */
    val who: String? get() = if (active) name.get() else null
    /** 弹窗里写“谁”：外部 AI 写它的名字，本机写当前智能体名。 */
    fun label(): String = if (active) (name.get()?.takeIf { it.isNotBlank() } ?: "外部 AI") + "（外部 AI）" else PersonaStore.shown
    /** 1.9.203：把提交线程上的标记带到工作线程（协调器的线程池）。 */
    fun <T> carry(remote: Boolean, who: String? = null, block: () -> T): T {
        val old = flag.get(); val oldName = name.get()
        if (remote) flag.set(true) else flag.remove()
        if (remote && who != null) name.set(who) else if (!remote) name.remove()
        try { return block() } finally {
            if (old == null) flag.remove() else flag.set(old)
            if (oldName == null) name.remove() else name.set(oldName)
        }
    }

    fun <T> run(block: () -> T): T = carry(true, null, block)
    fun <T> run(who: String?, block: () -> T): T = carry(true, who, block)
}
