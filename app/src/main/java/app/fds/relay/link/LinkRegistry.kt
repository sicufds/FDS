package app.fds.relay.link

/**
 * 本机的设备配对记录，两端通用。COMMITTING 不能执行任何工具；对方用配对时的那把私钥连上日常通道，才变为 ACTIVE。
 */
internal class LinkRegistry(private val store: Store, private val wall: () -> Long) {
    enum class State { COMMITTING, ACTIVE }
    /** pin：对方公钥摘要。extra：各端自己要存的内容（A 端为地址、密钥别名等），这里不解释。 */
    data class Row(val id: String, val pin: String, val name: String, val state: State, val created: Long, val last: Long,
                   val extra: Map<String, String> = emptyMap())
    /** save 返回之前必须已经落盘；失败要抛出。 */
    interface Store { fun load(): List<Row>; fun save(rows: List<Row>) }

    private var rows: List<Row> = store.load().also { l ->
        require(l.size <= MAX && l.distinctBy { it.id }.size == l.size && l.distinctBy { it.pin }.size == l.size) { "设备配对记录损坏" } }

    private fun valid(r: Row): Boolean = wall().let { now -> when (r.state) {
        State.COMMITTING -> now - r.created in 0..COMMIT_MS
        State.ACTIVE -> now - r.last in -CLOCK_SLACK..IDLE_MS
    } }
    private fun persist(next: List<Row>) { store.save(next); rows = next }

    @Synchronized fun commit(id: String, pin: String, name: String, extra: Map<String, String> = emptyMap()): Row {
        val keep = rows.filter(::valid)
        check(keep.size < MAX) { "已配对的设备达到上限" }
        check(keep.none { it.id == id || it.pin == pin }) { "重复的设备" }
        val now = wall()
        return Row(id, pin, name, State.COMMITTING, now, now, extra).also { persist(keep + it) }
    }
    /** 日常通道的 TLS 核对通过之后调用。返回空 = 不认识、已过期或已撤销。 */
    @Synchronized fun arrive(pin: String): Row? {
        val r = rows.singleOrNull { it.pin == pin }?.takeIf(::valid) ?: return null
        return r.copy(state = State.ACTIVE, last = wall()).also { n -> persist(rows.map { if (it.id == n.id) n else it }) }
    }
    @Synchronized fun active(id: String): Row? = rows.firstOrNull { it.id == id && it.state == State.ACTIVE }?.takeIf(::valid)
    @Synchronized fun all(): List<Row> = rows.filter(::valid)
    @Synchronized fun remove(id: String) { if (rows.any { it.id == id }) persist(rows.filterNot { it.id == id }) }

    companion object {
        const val MAX = 8
        const val COMMIT_MS = 15 * 60_000L
        const val IDLE_MS = 30 * 86_400_000L
        private const val CLOCK_SLACK = 86_400_000L
    }
}
