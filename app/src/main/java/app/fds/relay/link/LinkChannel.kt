package app.fds.relay.link

import java.nio.ByteBuffer

/** 中转站和手机之间的二进制帧：[类型 | 16 字节 sid | 内容]。 */
internal object LinkFrame {
    const val OPEN: Byte = 1; const val DATA: Byte = 2; const val CLOSE: Byte = 3
    const val PAIR: Byte = 1; const val DAILY: Byte = 2
    /** 一帧密文最多这么长，中转站按同样的数检查。 */
    const val MAX = 65_536
    class Frame(val type: Byte, val sid: String, val body: ByteArray)
    fun pack(type: Byte, sid: String, body: ByteArray = ByteArray(0)): ByteArray =
        ByteBuffer.allocate(17 + body.size).put(type).put(java.util.Base64.getUrlDecoder().decode(sid)).put(body).array()
    fun parse(b: ByteArray): Frame? = if (b.size !in 17..MAX + 17) null else Frame(b[0], LinkCode.encode(b.copyOfRange(1, 17)), b.copyOfRange(17, b.size))
}

/**
 * 一条加密通道加上拆消息：密文进，消息出。出任何错就关掉，不再使用。
 * ready、got、gone 在通道的锁里调用，里面不能等待。
 */
internal class LinkChannel(private val pipe: LinkPipe, private val pairing: Boolean, private val wire: (ByteArray) -> Unit) {
    var ready: (ByteArray) -> Unit = {}
    var got: (LinkWire.Message) -> Unit = {}
    /** 只会来一次。参数是原因；对方正常关掉或自己关掉时为空。 */
    var gone: (String) -> Unit = {}
    private val reader = LinkWire.Reader(pairing)
    private var told = false
    @Volatile var dead = false
        private set
    @Volatile var last = System.nanoTime()
        private set
    val peer: ByteArray? get() = pipe.peer

    private fun send(b: ByteArray) { var i = 0; while (i < b.size) { val n = minOf(LinkFrame.MAX, b.size - i); wire(b.copyOfRange(i, i + n)); i += n } }
    private fun run(cipher: ByteArray, plain: ByteArray) {
        if (dead) return
        try {
            val o = pipe.pump(cipher, plain); send(o.send); last = System.nanoTime()
            val p = pipe.peer
            if (p != null && !told) { told = true; ready(p) }
            if (o.plain.isNotEmpty() && !dead) for (m in reader.feed(o.plain)) { if (dead) break; got(m) }
        } catch (e: Exception) { close(if (e is LinkTls.Closed || e is LinkWire.Bad) e.message.orEmpty() else "通道出错") }
    }
    @Synchronized fun start() = run(ByteArray(0), ByteArray(0))
    @Synchronized fun receive(cipher: ByteArray) = run(cipher, ByteArray(0))
    /** 返回 false = 没发出去。 */
    @Synchronized fun say(m: LinkWire.Message): Boolean { if (dead || pipe.peer == null) return false; run(ByteArray(0), LinkWire.encode(m)); return !dead }
    fun say(type: String, build: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}): Boolean = say(LinkWire.message(type, pairing, build))
    @Synchronized fun close(why: String = "") { if (dead) return; dead = true; try { pipe.close() } catch (_: Exception) { }; gone(why) }
}
