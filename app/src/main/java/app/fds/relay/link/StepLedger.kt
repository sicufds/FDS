package app.fds.relay.link

import java.security.MessageDigest
import kotlinx.serialization.json.*

/**
 * 被控端的步骤记录，每个配对一份。保证同一步最多执行一次（docs/DEVICE-LINK.md 6.1）。
 * 登记成功不代表获准执行，权限由 Cage 另行判断。
 */
internal class StepLedger(private val store: Store) {
    enum class State(val over: Boolean) { RECEIVED(false), APPROVAL(false), RUNNING(false), SUCCEEDED(true), FAILED(true), CANCELLED(true), UNKNOWN(true) }
    /** partial：执行到一半被中止，之前的动作可能已经生效。 */
    data class Step(val seq: Long, val digest: String, val state: State, val partial: Boolean = false)
    data class Book(val floor: Long = 0, val steps: List<Step> = emptyList())
    /** save 返回之前必须已经落盘；失败要抛出。 */
    interface Store { fun load(): Book; fun save(book: Book) }

    sealed interface Admit {
        /** 第一次见到，可以继续往下走。 */
        object Fresh : Admit
        /** 见过：只回报状态。 */
        data class Known(val step: Step) : Admit
        /** 记录已清理的旧步骤：永不执行。 */
        object Expired : Admit
        /** 同一个步骤号换了内容。 */
        object Conflict : Admit
        /** 记录写不进去或在途太多：不执行。 */
        object Refused : Admit
    }

    private var broken = false
    private var book: Book

    init {
        val b = store.load()
        require(b.floor >= 0 && b.steps.all { it.seq > b.floor } && b.steps.zipWithNext().all { (a, c) -> a.seq < c.seq }) { "步骤记录损坏" }
        // RUNNING 必然先于执行落盘，所以没有 RUNNING 就确实没执行过
        val next = b.copy(steps = b.steps.map { when (it.state) {
            State.RECEIVED, State.APPROVAL -> it.copy(state = State.CANCELLED)
            State.RUNNING -> it.copy(state = State.UNKNOWN)
            else -> it
        } })
        if (next != b) store.save(next)
        book = next
    }

    private fun put(next: Book): Boolean = try { store.save(next); book = next; true } catch (_: Exception) { broken = true; false }

    @Synchronized fun admit(seq: Long, digest: String): Admit {
        if (seq <= book.floor) return Admit.Expired
        book.steps.firstOrNull { it.seq == seq }?.let { return if (it.digest == digest) Admit.Known(it) else Admit.Conflict }
        if (broken || book.steps.count { !it.state.over } >= MAX_LIVE) return Admit.Refused
        var steps = (book.steps + Step(seq, digest, State.RECEIVED)).sortedBy { it.seq }
        var floor = book.floor
        // 先抬高下限再丢记录：两者在同一次写入里完成
        while (steps.size > KEEP && steps.first().state.over) { floor = steps.first().seq; steps = steps.drop(1) }
        return if (put(Book(floor, steps))) Admit.Fresh else Admit.Refused
    }

    /** 返回 false = 不允许这样变化，或没能落盘。变为 RUNNING 返回 true 之后才可以开始执行。 */
    @Synchronized fun move(seq: Long, to: State, partial: Boolean = false): Boolean {
        val s = book.steps.firstOrNull { it.seq == seq } ?: return false
        val ok = when (s.state) {
            State.RECEIVED -> to == State.APPROVAL || to == State.RUNNING || to == State.CANCELLED
            State.APPROVAL -> to == State.RUNNING || to == State.CANCELLED
            State.RUNNING -> to.over
            else -> false
        }
        if (!ok || (broken && to == State.RUNNING)) return false
        val next = book.copy(steps = book.steps.map { if (it.seq == seq) it.copy(state = to, partial = partial && s.state == State.RUNNING) else it })
        if (put(next)) return true
        // 结束状态写不进去：本次照实回报；磁盘上仍是 RUNNING，重启后变为「结果未知」
        if (to.over) book = next
        return to.over
    }

    @Synchronized fun find(seq: Long): Step? = book.steps.firstOrNull { it.seq == seq }
    @Synchronized fun expired(seq: Long) = seq <= book.floor
    @Synchronized fun live(): List<Step> = book.steps.filter { !it.state.over }

    companion object {
        const val KEEP = 128
        const val MAX_LIVE = 2
        /** 键的先后不影响结果。 */
        fun digest(tool: String, args: JsonObject): String {
            fun sorted(e: JsonElement): JsonElement = when (e) {
                is JsonObject -> JsonObject(e.toSortedMap().mapValues { sorted(it.value) })
                is JsonArray -> JsonArray(e.map(::sorted))
                else -> e
            }
            val text = JsonArray(listOf(JsonPrimitive(tool), sorted(args))).toString()
            return LinkCode.encode(MessageDigest.getInstance("SHA-256").digest(text.toByteArray()))
        }
    }
}

/** 控制端的步骤号：先落盘再使用，绝不重复。读不出来就只能重新配对。 */
internal class StepCounter(private val load: () -> Long, private val save: (Long) -> Unit) {
    private var last = load().also { require(it >= 0) { "步骤计数损坏" } }
    @Synchronized fun next(): Long { val n = Math.addExact(last, 1); save(n); last = n; return n }
}
