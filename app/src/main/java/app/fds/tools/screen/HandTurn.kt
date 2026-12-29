package app.fds.tools.screen

/** 谁在用手指。只记账，不碰手机。pressing：现在有没有手指按着没松开，按着的只会是当前这一位的。 */
internal class Turns(private val now: () -> Long, private val pressing: () -> Boolean) {
    private var owner: String? = null; private var until = 0L; private var working = 0
    /** 在等的，从什么时候开始等。 */
    private val waiting = LinkedHashMap<String, Long>()
    /** 轮到了返回 true，用完必须 [done]。没轮到就排着，不等了要 [quit]。 */
    @Synchronized fun take(who: String): Boolean = got(who).also { if (it) waiting.remove(who) else waiting.getOrPut(who) { now() } }
    @Synchronized fun quit(who: String) { waiting.remove(who) }
    private fun got(who: String): Boolean {
        // 一个一直不停地点，别的也总能轮到：等够了就在两下之间换过去
        val next = waiting.entries.firstOrNull { it.key != who && now() - it.value >= FAIR }?.key
        if (owner == who && next != null && working == 0 && !pressing()) { owner = next; until = now() + 1_000; return false }
        if (owner != null && owner != who && (working > 0 || pressing() || now() < until)) return false
        if (owner != who) working = 0
        owner = who; working++; return true
    }
    private companion object { const val FAIR = 4_000L }
    /** 做完一下，再留 stay 毫秒：连着的几下中间不让别人插进来。 */
    @Synchronized fun done(who: String, stay: Long) { if (owner == who) { working = maxOf(0, working - 1); until = now() + stay } }
    /** 整个结束了，马上让出来。 */
    @Synchronized fun leave(who: String) { if (owner == who) { until = 0; if (working == 0) owner = null } }
}

/**
 * 屏幕只有一块：几个插件、手机里的智能体、外部智能体同时在跑时，点、滑、按住、换应用同一时间只让一个做，其余的排队。
 * 在核心执行每一步之前统一判断，轮到之后再重新核对权限和前面的应用。看画面不用排队；智能体自己的隐藏屏幕也不用。
 */
internal object HandTurn {
    const val BUSY = "另一个插件或智能体正在操作屏幕，等了一会儿尚未轮到，这一步没有做，${HandWatch.NOT_A_FAILURE}。过一会儿再试"
    private const val WAIT = 15_000L
    /** 智能体每一步之间要想一会儿，留久一点；插件的动作是连着的。 */
    private const val AGENT = 8_000L; private const val PLUGIN = 1_500L
    private val turns = Turns({ System.nanoTime() / 1_000_000 }) { HeldFingers.now != null }
    private fun plugin(who: String) = who.startsWith("local:" + app.fds.plugin.Plugins.ROLE)

    /** 等到轮到自己。等不到、中途被停掉都返回 false。只能在后台线程调用。 */
    fun wait(who: String, live: () -> Boolean): Boolean {
        val end = System.nanoTime() + WAIT * 1_000_000
        try { while (true) { if (!live()) return false; if (turns.take(who)) return true; if (System.nanoTime() > end) return false; Thread.sleep(40) } }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); return false } finally { turns.quit(who) }
    }
    fun done(who: String) = turns.done(who, if (plugin(who)) PLUGIN else AGENT)
    fun leave(who: String) = turns.leave(who)
}
