package app.fds.core.cage

import androidx.test.platform.app.InstrumentationRegistry
import app.fds.relay.link.*
import java.security.SecureRandom
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** 真实的系统 TLS 和 Keystore，两端在同一进程里用内存互连。Android 11、12、15 都要通过。 */
class LinkTlsDeviceTest {
    private val random: (Int) -> ByteArray = { ByteArray(it).also(SecureRandom()::nextBytes) }
    private val a = LinkKeys.newAlias(random); private val stranger = LinkKeys.newAlias(random); private val b = LinkKeys.EXECUTOR

    @Before fun keys() {
        check(InstrumentationRegistry.getInstrumentation().targetContext.packageName == "app.fds.android.securitytest")
        assertThrows("never created on open", IllegalArgumentException::class.java) { LinkKeys.manager(a) }
        for (k in listOf(a, b, stranger)) LinkKeys.create(k)
    }
    @After fun clean() { for (k in listOf(a, b, stranger)) LinkKeys.delete(k); assertNull(LinkKeys.pin(a)) }

    /** 把两端接起来。damage 可以改动传输中的密文。 */
    private inner class Pipe(val x: LinkTls, val y: LinkTls, val damage: (ByteArray) -> ByteArray = { it }) {
        val toX = java.io.ByteArrayOutputStream(); val toY = java.io.ByteArrayOutputStream()
        private fun move(from: ByteArray, first: Boolean) {
            var data = from; var y2x = first
            repeat(200) {
                if (data.isEmpty()) return
                var back = ByteArray(0)
                // 拆成小块，模拟中转站分帧
                for (part in data.toList().chunked(60_000)) {
                    val out = (if (y2x) x else y).pump(damage(part.toByteArray()))
                    (if (y2x) toX else toY).write(out.plain); back += out.send
                }
                data = back; y2x = !y2x
            }
            fail("never settled")
        }
        fun shake() { move(x.pump().send, false); assertNotNull(x.peer); assertNotNull(y.peer) }
        fun fromX(b: ByteArray) = move(x.pump(plain = b).send, false)
        fun fromY(b: ByteArray) = move(y.pump(plain = b).send, true)
    }
    private fun java.io.ByteArrayOutputStream.take(r: LinkWire.Reader) = toByteArray().let { reset(); r.feed(it) }
    private fun b64(s: String?) = java.util.Base64.getUrlDecoder().decode(s)
    private fun JsonObjectBuilder.bytes(k: String, v: ByteArray) = put(k, LinkCode.encode(v))

    @Test fun pairThenReconnectWithTheSameKeyAndMoveAPicture() {
        val now = { System.currentTimeMillis() }
        var rows = emptyList<LinkRegistry.Row>()
        val registry = LinkRegistry(object : LinkRegistry.Store { override fun load() = rows; override fun save(r: List<LinkRegistry.Row>) { rows = r } }, now)
        val link = LinkCode.encode(random(32)); val tag = random(32)
        val ta = LinkTls(true, a, LinkTls.PAIRING) { true }; val tb = LinkTls(false, b, LinkTls.PAIRING) { true }
        val p = Pipe(ta, tb); p.shake()
        assertArrayEquals(LinkKeys.pin(b), ta.peer); assertArrayEquals(LinkKeys.pin(a), tb.peer)
        val ca = LinkPairing.Controller(LinkKeys.pin(a)!!, ta.peer!!, random, now); val eb = LinkPairing.Executor(tb.peer!!, LinkKeys.pin(b)!!, random, now)
        val ra = LinkWire.Reader(true); val rb = LinkWire.Reader(true)
        fun say(type: String, build: JsonObjectBuilder.() -> Unit = {}) = LinkWire.encode(LinkWire.message(type, true, build))
        p.fromX(say("pair1") { put("name", "主力机"); put("model", "x"); bytes("commit", ca.commit()!!) })
        val nB = eb.promise(b64(p.toY.take(rb).single().text("commit")))!!
        p.fromY(say("pair2") { put("name", "备用机"); bytes("n", nB) })
        val nA = ca.reveal(b64(p.toX.take(ra).single().text("n")))!!
        p.fromX(say("pair3") { bytes("n", nA) }); assertTrue(eb.reveal(b64(p.toY.take(rb).single().text("n"))))
        assertEquals(ca.check, eb.check)
        assertTrue(ca.confirm()); p.fromX(say("confirm")); assertEquals("confirm", p.toY.take(rb).single().type)
        assertTrue(eb.peerConfirmed()); assertTrue(eb.approve())
        assertTrue(eb.finish { registry.commit(link, LinkCode.encode(tb.peer!!), "主力机") })
        p.fromY(say("linked") { put("link", link); bytes("tag", tag); put("device", "d".repeat(32)) })
        assertEquals(link, p.toX.take(ra).single().text("link")); assertTrue(ca.linked()); ta.close(); tb.close()
        assertNull("no tools before the first real connection", registry.active(link))

        val pinB = LinkKeys.pin(b)!!
        val da = LinkTls(true, a, LinkTls.DAILY) { LinkCode.same(it, pinB) }
        val db = LinkTls(false, b, LinkTls.DAILY) { pin -> registry.all().any { it.pin == LinkCode.encode(pin) } }
        val q = Pipe(da, db); q.shake()
        assertEquals(link, registry.arrive(LinkCode.encode(db.peer!!))!!.id); assertNotNull(registry.active(link))
        val image = "A".repeat(890_000)
        q.fromY(LinkWire.encode(LinkWire.message("result") { put("seq", 1); put("state", "SUCCEEDED"); put("text", "ok"); put("image", image); put("mime", "image/jpeg") }))
        assertEquals(image, q.toX.take(LinkWire.Reader(false)).single().text("image"))
        q.fromX(LinkWire.encode(LinkWire.message("ping"))); assertEquals("ping", q.toY.take(LinkWire.Reader(false)).single().type)
        // 撤销后同一把钥匙进不来
        registry.remove(link)
        refused(LinkTls(true, a, LinkTls.DAILY) { true }, LinkTls(false, b, LinkTls.DAILY) { pin -> registry.all().any { it.pin == LinkCode.encode(pin) } })
    }

    private fun refused(x: LinkTls, y: LinkTls, damage: (ByteArray) -> ByteArray = { it }) {
        val p = Pipe(x, y, damage)
        assertThrows(LinkTls.Closed::class.java) { p.shake(); p.fromX(LinkWire.encode(LinkWire.message("ping"))) }
        assertEquals("nothing may be delivered", 0, p.toY.size()); assertEquals(0, p.toX.size())
    }

    @Test fun strangersWrongDevicesAndTamperingGetNothing() {
        val pinA = LinkKeys.pin(a)!!; val pinB = LinkKeys.pin(b)!!
        val knowsA: (ByteArray) -> Boolean = { LinkCode.same(it, pinA) }; val knowsB: (ByteArray) -> Boolean = { LinkCode.same(it, pinB) }
        refused(LinkTls(true, stranger, LinkTls.DAILY, knowsB), LinkTls(false, b, LinkTls.DAILY, knowsA))
        refused(LinkTls(true, a, LinkTls.DAILY, knowsB), LinkTls(false, b, LinkTls.PAIRING, knowsA))
        refused(LinkTls(true, a, LinkTls.DAILY) { false }, LinkTls(false, b, LinkTls.DAILY, knowsA))
        // 握手之后改一个字节
        val x = LinkTls(true, a, LinkTls.DAILY, knowsB); val y = LinkTls(false, b, LinkTls.DAILY, knowsA); Pipe(x, y).shake()
        val wire = x.pump(plain = "secret".toByteArray()).send; val again = wire.copyOf()
        wire[wire.size - 1] = (wire.last().toInt() xor 1).toByte()
        assertThrows(LinkTls.Closed::class.java) { y.pump(wire) }; assertThrows("stays closed", LinkTls.Closed::class.java) { y.pump(again) }
        // 重放同一段密文
        val u = LinkTls(true, a, LinkTls.DAILY, knowsB); val v = LinkTls(false, b, LinkTls.DAILY, knowsA); Pipe(u, v).shake()
        val once = u.pump(plain = "once".toByteArray()).send
        assertEquals("once", String(v.pump(once).plain)); assertThrows(LinkTls.Closed::class.java) { v.pump(once) }
    }
}
