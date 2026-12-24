package app.fds.relay

import app.fds.ApprovalCard
import app.fds.core.cage.Cls
import app.fds.core.cage.ToolEffect

/**
 * 弹窗 60 秒没人回应的操作，再留 10 分钟等用户决定。每一项仍然只由用户本人点一次才执行一次，没有回应就作废。
 * 只在内存里，不落盘：FDS 被关掉、连接被撤销，就什么都不剩。
 * 这里只管状态；核对权限和执行在 [Item.run] 里，由提出请求的入口提供。
 */
internal class HeldRequests(private val now: () -> Long, private val keepMs: Long = KEEP_MS, private val max: Int = 3) {
    enum class State { WAITING, RUNNING, DONE, REFUSED, EXPIRED }

    class Item(val id: Int, val owner: String, val key: String, val card: ApprovalCard.Spec, val until: Long,
               /** 连接还在、权限没有被改过。不成立就不能再让用户同意。 */
               val valid: () -> Boolean,
               /** 用户同意之后才调用，参数是用户的选择。返回（成功没，结果）。 */
               val run: (Int) -> Pair<Boolean, String>) {
        var state = State.WAITING; internal set
        var result: Pair<Boolean, String>? = null; internal set
        /** 结果已经告诉过智能体。之后再发同样的操作就是一次新的操作。 */
        var told = false; internal set
        var endedAt = 0L; internal set
    }

    private val items = LinkedHashMap<Int, Item>()
    private var last = 0
    private val lock = Object()

    private fun sweep() {
        val t = now()
        for (i in items.values) if (i.state == State.WAITING && (t >= i.until || !i.valid())) { i.state = State.EXPIRED; i.endedAt = t }
        items.values.removeIf { it.endedAt > 0 && t - it.endedAt > keepMs }
    }

    /** 同一个连接同时最多留 max 项，满了返回空，按没有回应处理，不让通知堆满。 */
    fun add(owner: String, key: String, card: ApprovalCard.Spec, valid: () -> Boolean, run: (Int) -> Pair<Boolean, String>): Item? = synchronized(lock) {
        sweep()
        if (items.values.count { it.owner == owner && it.state == State.WAITING } >= max) return null
        Item(++last, owner, key, card, now() + keepMs, valid, run).also { items[it.id] = it }
    }

    /** 智能体又发了一次同样的操作：还在等、正在做、或做完了还没告诉它的，都不重新弹窗，也不做第二遍。 */
    fun same(owner: String, key: String): Item? = synchronized(lock) {
        sweep()
        items.values.lastOrNull { it.owner == owner && it.key == key && (it.state == State.WAITING || it.state == State.RUNNING || (it.state == State.DONE && !it.told)) }
    }

    /** 不再需要用户同意（例如用户刚刚放行了同一范围）：撤下来，免得点了又做一遍。 */
    fun withdraw(id: Int) = synchronized(lock) { items[id]?.takeIf { it.state == State.WAITING }?.let { it.state = State.EXPIRED; it.endedAt = now() }; lock.notifyAll() }

    /** 用户点开时看的内容。已经作废、已经回答过的返回空。 */
    fun open(id: Int): Item? = synchronized(lock) { sweep(); items[id]?.takeIf { it.state == State.WAITING } }

    fun state(id: Int): State? = synchronized(lock) { sweep(); items[id]?.state }

    /** 这个来源正在等用户的那一项。 */
    fun waiting(owner: String): Item? = synchronized(lock) { sweep(); items.values.lastOrNull { it.owner == owner && it.state == State.WAITING } }

    /** 用户的回答。只有第一次算数；返回空 = 已经作废。允许时在当前线程执行，只能在后台线程调用。 */
    fun answer(id: Int, choice: Int): Item? {
        val item = synchronized(lock) {
            sweep()
            val i = items[id]?.takeIf { it.state == State.WAITING } ?: return null
            if (choice != ApprovalCard.ALLOW && choice != ApprovalCard.ALLOW_CHECKED) {
                i.state = State.REFUSED; i.endedAt = now(); lock.notifyAll(); return i
            }
            i.state = State.RUNNING; i
        }
        val r = try { item.run(choice) } catch (e: Exception) { false to ("FDS 出错了：" + (e.message ?: e.javaClass.simpleName).take(120)) }
        synchronized(lock) { item.result = r; item.state = State.DONE; item.endedAt = now(); lock.notifyAll() }
        return item
    }

    /** 智能体来问结果，最多等 waitMs。只能看自己提出的。还没做完一律返回没成功：命令层会把成功当成已经做了，后面的步骤也会接着执行。 */
    fun result(owner: String, id: Int, waitMs: Long): Pair<Boolean, String> = synchronized(lock) {
        val end = now() + waitMs
        while (true) {
            sweep()
            val i = items[id]?.takeIf { it.owner == owner } ?: return false to "没有 $id 号请求，或结果已经过期。"
            when (i.state) {
                State.DONE -> { i.told = true; return i.result ?: (false to "结果不明，请先查看再决定。") }
                State.REFUSED -> return false to REFUSED
                State.EXPIRED -> return false to "$id 号请求已经作废，没有执行：用户一直没有回应，或连接、权限有变化。请直接问用户。"
                else -> {}
            }
            val left = end - now()
            if (left <= 0) return false to if (i.state == State.RUNNING) "用户已同意，$id 号请求正在执行，还没有结果。稍后再执行 fds wait $id。"
                else "用户还没有回应，$id 号请求仍在手机通知栏里，还有约 ${(i.until - now() + 59_999L) / 60_000L} 分钟有效。请告诉用户去看手机，不要重复提交。"
            lock.wait(minOf(left, 1_000L))
        }
        @Suppress("UNREACHABLE_CODE") (false to "")
    }

    companion object {
        const val KEEP_MS = 10 * 60_000L
        const val REFUSED = "用户在手机上拒绝了这个操作。请停下来问用户，不要换个方法重试。"
        const val SILENT = "用户 60 秒内没有回应，这一步没有执行。请告诉用户去看手机，等用户说好了再试。"

        fun waiting(id: Int) = "用户 60 秒内没有回应（不是拒绝），这一步还没有执行。请求留在手机通知栏里，10 分钟内用户点允许就会自动执行，编号 $id。" +
            "不要重复提交；用 fds wait $id 等结果，或告诉用户去看手机。"

        /**
         * 能不能留到以后再做。屏幕操作、系统命令要看当时的画面；个人信息、通知和剪贴板过一会就不是用户当初同意的那份；
         * 代为发送消息和委托要用户当面决定。这些过了 60 秒就作废。
         */
        fun allowed(e: ToolEffect?): Boolean = e != null && !e.delegates &&
            e.classes.none { it in setOf(Cls.B, Cls.C2, Cls.P1, Cls.P2, Cls.E3, Cls.E4, Cls.REQUEST, Cls.FORBIDDEN) }
    }
}
