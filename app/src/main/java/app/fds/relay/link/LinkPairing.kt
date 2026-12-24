package app.fds.relay.link

/**
 * 首次配对的两端。只管先后和核对，不碰网络、界面、存储。每个对象只用一次：出错、超时、不一致后不能继续。
 * pinA、pinB 必须取自各自的 TLS 会话，不能取自消息。
 */
internal sealed class LinkPairing(private val now: () -> Long) {
    enum class End(val text: String) {
        MISMATCH("两台手机的核对码不一致，已取消"), CANCELLED("已取消"), EXPIRED("超过两分钟没有完成，请重新配对"),
        PROTOCOL("对方的配对信息不正确，已取消"), DISCONNECTED("连接断开，请重新配对"), STORAGE("没能保存配对记录，请重试")
    }
    private val started = now()
    var end: End? = null
        private set
    var check: String? = null
        protected set
    protected var done = false

    fun live(): Boolean {
        if (end == null && !done && now() - started !in 0 until LIMIT_MS) end = End.EXPIRED
        return end == null && !done
    }
    fun stop(why: End) { if (!done && end == null) end = why }
    protected fun bad(): Nothing? { stop(End.PROTOCOL); return null }

    /** 发起控制的手机。 */
    class Controller(private val pinA: ByteArray, private val pinB: ByteArray, random: (Int) -> ByteArray, now: () -> Long) : LinkPairing(now) {
        private val nA = random(LinkCode.SIZE)
        private var step = 0
        fun commit(): ByteArray? = if (!live() || step != 0) bad() else { step = 1; LinkCode.commit(nA, pinA, pinB) }
        /** 收到 nB 才交出 nA。 */
        fun reveal(nB: ByteArray): ByteArray? {
            if (!live() || step != 1 || nB.size != LinkCode.SIZE) return bad()
            step = 2; check = LinkCode.check(pinA, pinB, nA, nB)
            return nA
        }
        /** 本人点了「一致」。 */
        fun confirm(): Boolean = if (!live() || step != 2) false else { step = 3; true }
        /** 对方只能在本人确认之后才说配对成立。 */
        fun linked(): Boolean = if (!live() || step != 3) { bad(); false } else { done = true; true }
    }

    /** 被控制的手机。 */
    class Executor(private val pinA: ByteArray, private val pinB: ByteArray, random: (Int) -> ByteArray, now: () -> Long) : LinkPairing(now) {
        private val nB = random(LinkCode.SIZE)
        private var promised: ByteArray? = null
        private var peer = false
        private var self = false
        fun promise(commit: ByteArray): ByteArray? {
            if (!live() || promised != null || commit.size != LinkCode.SIZE) return bad()
            promised = commit.copyOf(); return nB
        }
        fun reveal(nA: ByteArray): Boolean {
            val c = promised
            if (!live() || c == null || check != null || nA.size != LinkCode.SIZE ||
                !LinkCode.same(c, LinkCode.commit(nA, pinA, pinB))) { bad(); return false }
            check = LinkCode.check(pinA, pinB, nA, nB); return true
        }
        fun peerConfirmed(): Boolean = if (!live() || check == null || peer) { bad(); false } else { peer = true; true }
        /** 只能由本机的确认页调用。 */
        fun approve(): Boolean = if (!live() || check == null) false else { self = true; true }
        /** 两边都确认了才执行 save；保存成功才算完成。 */
        fun finish(save: () -> Unit): Boolean {
            if (!live() || !peer || !self) return false
            return try { save(); done = true; true } catch (_: Exception) { stop(End.STORAGE); false }
        }
    }
    companion object { const val LIMIT_MS = 120_000L }
}
