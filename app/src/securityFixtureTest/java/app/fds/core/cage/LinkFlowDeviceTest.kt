package app.fds.core.cage

import androidx.test.platform.app.InstrumentationRegistry
import app.fds.relay.link.*
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** 用系统的加密和真的钥匙，把两端完整走一遍：配对、执行、传图、断线重连、撤销。中转站换成内存里的。 */
class LinkFlowDeviceTest {
    private val random: (Int) -> ByteArray = { ByteArray(it).also(SecureRandom()::nextBytes) }
    private val alias = LinkKeys.newAlias(random)
    private fun until(what: String, f: () -> Boolean) { val end = System.currentTimeMillis() + 15_000; while (!f()) { assertTrue(what, System.currentTimeMillis() < end); Thread.sleep(20) } }
    private fun registry() = LinkRegistry(object : LinkRegistry.Store { var r = emptyList<LinkRegistry.Row>(); override fun load() = r; override fun save(rows: List<LinkRegistry.Row>) { r = rows } }, System::currentTimeMillis)
    @After fun clean() { LinkKeys.delete(alias); LinkKeys.delete(LinkKeys.EXECUTOR) }

    @Test fun twoPhonesPairWorkReconnectAndPart() {
        check(InstrumentationRegistry.getInstrumentation().targetContext.packageName == "app.fds.android.securitytest")
        LinkKeys.create(alias); LinkKeys.create(LinkKeys.EXECUTOR)
        val wires = ConcurrentHashMap<String, Pair<(ByteArray) -> Unit, (String) -> Unit>>(); val relay = Executors.newSingleThreadExecutor()
        val picture = random(600_000); var runs = 0; val tags = HashMap<String, String>(); var count = 0L; var plain = false
        val host = LinkHost(registry(), { StepLedger(object : StepLedger.Store { override fun load() = StepLedger.Book(); override fun save(book: StepLedger.Book) {} }) }, object : LinkHost.Runner {
            override fun run(link: String, name: String, tool: String, args: JsonObject, stopped: () -> Boolean): LinkHost.Done { runs++; return LinkHost.Done(true, "机密内容 $args", Base64.getEncoder().encodeToString(picture), "image/png") }
            override fun generation(link: String) = 0L
        }, { "d".repeat(32) }, { "备用机" }, "B", "1", 35, { p, ok -> LinkTls(false, LinkKeys.EXECUTOR, if (p) LinkTls.PAIRING else LinkTls.DAILY, ok) }, { LinkKeys.pin(LinkKeys.EXECUTOR)!! }, random, System::currentTimeMillis) { }
        fun look(b: ByteArray) { if (String(b, Charsets.ISO_8859_1).contains(String("机密内容".toByteArray(), Charsets.ISO_8859_1))) plain = true }
        fun net() = host.online(object : LinkHost.Net { override fun text(type: String, build: JsonObjectBuilder.() -> Unit) {}
            override fun bytes(b: ByteArray) { look(b); val f = LinkFrame.parse(b)!!; relay.execute { val w = wires[f.sid] ?: return@execute; if (f.type == LinkFrame.CLOSE) { wires.remove(f.sid); w.second("") } else w.first(f.body) } } })
        net()
        val dialer = object : LinkClient.Dialer { override fun dial(path: String, tag: String?, got: (ByteArray) -> Unit, gone: (String) -> Unit): LinkClient.Wire {
            val sid = LinkCode.encode(random(16)); wires[sid] = got to gone; host.frame(LinkFrame.pack(LinkFrame.OPEN, sid, byteArrayOf(if (tag == null) LinkFrame.PAIR else LinkFrame.DAILY)))
            return object : LinkClient.Wire { override fun send(b: ByteArray) { look(b); host.frame(LinkFrame.pack(LinkFrame.DATA, sid, b)) }; override fun close() { wires.remove(sid); host.frame(LinkFrame.pack(LinkFrame.CLOSE, sid)) } } } }
        val mine = registry(); val client = LinkClient(mine, { StepCounter({ count }) { count = it } }, { tags[it] }, dialer, { a, p, ok -> LinkTls(true, a, if (p) LinkTls.PAIRING else LinkTls.DAILY, ok) }, { "主力机" }, "A", "1", 35)

        val o = host.offer()!!; val j = client.Joining(alias, LinkKeys.pin(alias)!!, random, System::currentTimeMillis) { r, t -> tags[r.id] = t }; j.dial(o.code)
        until("check ${o.problem} ${j.problem}") { o.phase == LinkHost.Phase.CHECK && j.phase == LinkClient.Phase.CHECK }; assertEquals(o.check, j.check)
        assertTrue(j.confirm()); assertEquals("", o.approve()); until("linked ${j.problem}") { j.phase == LinkClient.Phase.DONE }
        val id = mine.all().single().id
        fun call() = client.call(id, "fds", buildJsonObject { put("command", "fds screen shot") }, 30_000) { false }
        val t = System.nanoTime(); val r = call(); assertTrue(r.text, r.ok && "screen shot" in r.text); assertArrayEquals(picture, r.image); assertFalse("the relay must only see ciphertext", plain)
        val first = (System.nanoTime() - t) / 1_000_000; val u = System.nanoTime(); call(); android.util.Log.i("FdsLive", "NOTICE link: first call with a 600 KB picture $first ms, next ${(System.nanoTime() - u) / 1_000_000} ms")
        host.offline(); relay.submit { wires.values.toList().forEach { it.second("连接断开") }; wires.clear() }.get(); net(); assertTrue(call().ok); assertEquals(3, runs); assertEquals(3L, count)
        host.revoke(id); assertThrows(LinkClient.Offline::class.java) { until("dropped") { !client.connected(id) }; call() }; assertEquals(3, runs)
    }
}
