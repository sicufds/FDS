package app.fds.relay.link

import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** 两端的完整流程，用内存里的中转站和不加密的通道。真的加密在 LinkTlsDeviceTest。 */
class LinkFlowTest {
    private val random: (Int) -> ByteArray = { ByteArray(it).also(SecureRandom()::nextBytes) }
    private fun until(what: String, ms: Long = 8_000, f: () -> Boolean) { val end = System.currentTimeMillis() + ms; while (!f()) { assertTrue(what, System.currentTimeMillis() < end); Thread.sleep(10) } }

    /** 只交换公钥摘要，不加密。 */
    private class Plain(private val mine: ByteArray, private val accept: (ByteArray) -> Boolean) : LinkPipe {
        override var peer: ByteArray? = null; private var said = false; private var dead = false; private var held = ByteArray(0)
        override fun pump(cipher: ByteArray, plain: ByteArray): LinkTls.Out {
            if (dead) throw LinkTls.Closed("通道已关闭")
            var out = ByteArray(0); if (!said) { said = true; out += mine }
            var got = cipher
            if (peer == null) { held += cipher; got = ByteArray(0); if (held.size >= 32) { val p = held.copyOf(32); if (!accept(p)) throw LinkTls.Closed("不认识的设备"); peer = p; got = held.copyOfRange(32, held.size) } }
            return LinkTls.Out(out + plain, got)
        }
        override fun close() { dead = true }
    }
    private class Mem { var rows = emptyList<LinkRegistry.Row>(); val books = HashMap<String, StepLedger.Book>(); val count = HashMap<String, Long>(); val tags = HashMap<String, String>()
        val registry = LinkRegistry(object : LinkRegistry.Store { override fun load() = rows; override fun save(r: List<LinkRegistry.Row>) { rows = r } }, System::currentTimeMillis)
        fun ledger(id: String) = StepLedger(object : StepLedger.Store { override fun load() = books[id] ?: StepLedger.Book(); override fun save(b: StepLedger.Book) { books[id] = b } }) }

    private inner class World {
        val pinA = random(32); val pinB = random(32); val a = Mem(); val b = Mem(); val runs = AtomicInteger(); val forgot = ArrayList<String>()
        @Volatile var act: (String, JsonObject, () -> Boolean) -> LinkHost.Done = { t, x, _ -> LinkHost.Done(true, "$t $x") }
        @Volatile var generation = 0L
        lateinit var host: LinkHost
        private var tags = emptyList<String>(); private var slot = ""; private val wires = java.util.concurrent.ConcurrentHashMap<String, Pair<(ByteArray) -> Unit, (String) -> Unit>>()
        private val relay = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }
        @Volatile var up = false; @Volatile var lag = 0L
        fun boot() {
            host = LinkHost(b.registry, b::ledger, object : LinkHost.Runner {
                override fun run(link: String, name: String, tool: String, args: JsonObject, stopped: () -> Boolean): LinkHost.Done { runs.incrementAndGet(); return act(tool, args, stopped) }
                override fun generation(link: String) = generation
            }, { "d".repeat(32) }, { "备用机" }, "M", "1.9", 31, { _, ok -> Plain(pinB, ok) }, { pinB }, random, System::currentTimeMillis) { forgot.add(it) }
            net()
        }
        fun net() { up = true; host.online(object : LinkHost.Net {
            override fun text(type: String, build: JsonObjectBuilder.() -> Unit) { val o = buildJsonObject(build); when (type) { "link_allow" -> tags = o["tags"]!!.jsonArray.map { it.jsonPrimitive.content }; "link_slot" -> { slot = o["slot"]!!.jsonPrimitive.content; host.slotReply(slot, true) } } }
            override fun bytes(b: ByteArray) { val f = LinkFrame.parse(b)!!; relay.execute { val w = wires[f.sid] ?: return@execute; if (f.type == LinkFrame.CLOSE) { wires.remove(f.sid); w.second("") } else { assertTrue(f.body.size <= LinkFrame.MAX); w.first(f.body) } } } }) }
        /** 中转站断开。 */
        fun cut() { up = false; host.offline(); relay.submit { wires.values.forEach { it.second("连接断开") }; wires.clear() }.get() }
        val dialer = object : LinkClient.Dialer { override fun dial(path: String, tag: String?, got: (ByteArray) -> Unit, gone: (String) -> Unit): LinkClient.Wire {
            if (!up) throw LinkClient.Offline("那台手机不在线")
            val pair = path.startsWith("/link-pair/"); if (pair) { if (path.substringAfterLast('/') != slot) throw LinkClient.Offline("配对码不对"); slot = "" }
            else if (LinkCode.tagHash(java.util.Base64.getUrlDecoder().decode(tag)) !in tags) throw LinkClient.Offline("没有配对")
            val sid = LinkCode.encode(random(16)); wires[sid] = got to gone; host.frame(LinkFrame.pack(LinkFrame.OPEN, sid, byteArrayOf(if (pair) LinkFrame.PAIR else LinkFrame.DAILY)))
            return object : LinkClient.Wire { override fun send(b: ByteArray) { if (lag > 0) Thread.sleep(lag); if (wires.containsKey(sid)) host.frame(LinkFrame.pack(LinkFrame.DATA, sid, b)) }; override fun close() { if (wires.remove(sid) != null) host.frame(LinkFrame.pack(LinkFrame.CLOSE, sid)) } } } }
        val client = LinkClient(a.registry, { id -> StepCounter({ a.count[id] ?: 0 }) { a.count[id] = it } }, { a.tags[it] }, dialer, { _, _, ok -> Plain(pinA, ok) }, { "主力机" }, "N", "1.9", 35)
        fun join() = client.Joining("x", pinA, random, System::currentTimeMillis) { r, t -> a.tags[r.id] = t }
        fun pair(): String { val o = host.offer()!!; val j = join(); j.dial(o.code.lowercase()); until("核对码") { o.phase == LinkHost.Phase.CHECK && j.phase == LinkClient.Phase.CHECK }
            assertEquals(o.check, j.check); assertEquals("主力机（N）", o.who); assertTrue(j.confirm()); assertEquals("", o.approve()); until("配好") { j.phase == LinkClient.Phase.DONE && o.phase == LinkHost.Phase.DONE }
            return a.registry.all().single().id }
        fun call(id: String, tool: String = "fds", x: Int = 0, limit: Long = 20_000, stop: () -> Boolean = { false }) = client.call(id, tool, buildJsonObject { put("x", x) }, limit, stop)
    }

    @Test fun pairThenRunStepsOnceEach() {
        val w = World().apply { boot() }; val id = w.pair()
        assertEquals("配好还没连过，不能执行", LinkRegistry.State.COMMITTING, w.b.rows.single().state)
        val r = w.call(id, x = 7); assertTrue(r.text, r.ok); assertEquals("fds {\"x\":7}", r.text); assertEquals(LinkRegistry.State.ACTIVE, w.b.rows.single().state)
        val pic = random(500_000); w.act = { _, _, _ -> LinkHost.Done(true, "图", java.util.Base64.getEncoder().encodeToString(pic), "image/png", setOf("SCREEN")) }
        w.call(id).let { assertArrayEquals(pic, it.image); assertEquals(listOf("SCREEN"), it.holds) }
        w.act = { _, _, _ -> LinkHost.Done(false, "用户拒绝了。") }; w.call(id).let { assertFalse(it.ok); assertEquals("FAILED", it.state); assertEquals("用户拒绝了。", it.text) }
        assertEquals(3, w.runs.get()); assertEquals(3L, w.a.count[id])
    }

    @Test fun aLostConnectionIsAskedAboutAndNeverRepeated() {
        val w = World().apply { boot() }; val id = w.pair(); w.call(id)
        val inside = CountDownLatch(1); val go = CountDownLatch(1)
        w.act = { _, _, _ -> inside.countDown(); go.await(10, TimeUnit.SECONDS); LinkHost.Done(true, "做完了") }
        var got: LinkClient.Answer? = null; val t = Thread { got = w.call(id) }.apply { start() }
        assertTrue(inside.await(5, TimeUnit.SECONDS)); w.cut(); Thread.sleep(300); go.countDown(); Thread.sleep(300); w.net(); t.join(10_000)
        assertEquals("做完了", got!!.text); assertEquals("只做一次", 2, w.runs.get())
    }

    @Test fun afterARestartTheResultIsUnknownNotRedone() {
        val w = World().apply { boot() }; val id = w.pair(); w.call(id)
        val inside = CountDownLatch(1); w.act = { _, _, s -> inside.countDown(); while (!s()) Thread.sleep(20); LinkHost.Done(true, "") }
        var got: LinkClient.Answer? = null; val t = Thread { got = w.call(id) }.apply { start() }
        assertTrue(inside.await(5, TimeUnit.SECONDS)); val kept = w.b.books.toMap(); w.cut(); w.b.books.putAll(kept); w.boot(); t.join(10_000)
        assertEquals("UNKNOWN", got!!.state); assertEquals(2, w.runs.get())
    }

    @Test fun stoppingReachesTheOtherPhone() {
        val w = World().apply { boot() }; val id = w.pair(); w.call(id)
        val inside = CountDownLatch(1); w.act = { _, _, s -> inside.countDown(); while (!s()) try { Thread.sleep(20) } catch (_: InterruptedException) { }; LinkHost.Done(false, "停了") }
        val r = w.call(id) { inside.count == 0L }; assertEquals("CANCELLED", r.state); assertTrue(r.text, "可能已经生效" in r.text)
        w.act = { _, _, _ -> LinkHost.Done(true, "下一步") }; assertEquals("下一步", w.call(id).text)
        // 对方怎么都不停
        val free = CountDownLatch(1); w.act = { _, _, _ -> while (free.count > 0) try { free.await() } catch (_: InterruptedException) { }; LinkHost.Done(true, "") }
        val u = w.call(id, limit = 300); assertEquals("UNKNOWN", u.state); free.countDown()
    }

    @Test fun revokedDevicesGetNothingAndLateResultsStay() {
        val w = World().apply { boot() }; val id = w.pair(); w.call(id)
        val inside = CountDownLatch(1); w.act = { _, _, s -> inside.countDown(); while (!s()) try { Thread.sleep(20) } catch (_: InterruptedException) { }; LinkHost.Done(true, "秘密") }
        var got: LinkClient.Answer? = null; val t = Thread { got = w.call(id, limit = 1_000) }.apply { start() }
        assertTrue(inside.await(5, TimeUnit.SECONDS)); w.host.revoke(id); t.join(15_000); assertFalse("秘密" in got!!.text); assertFalse(got!!.ok)
        assertEquals(listOf(id), w.forgot); val n = w.runs.get(); assertThrows(LinkClient.Offline::class.java) { w.call(id) }; assertEquals(n, w.runs.get())
    }

    @Test fun aChangedPermissionWithdrawsTheKeptResult() {
        val w = World().apply { boot() }; val id = w.pair(); w.call(id)
        val inside = CountDownLatch(1); val go = CountDownLatch(1); w.act = { _, _, _ -> inside.countDown(); go.await(10, TimeUnit.SECONDS); LinkHost.Done(true, "内容") }
        var got: LinkClient.Answer? = null; val t = Thread { got = w.call(id) }.apply { start() }
        assertTrue(inside.await(5, TimeUnit.SECONDS)); w.cut(); go.countDown(); Thread.sleep(300); w.generation = 1; w.net(); t.join(10_000)
        assertEquals("SUCCEEDED", got!!.state); assertTrue(got!!.text, "已过期" in got!!.text)
    }

    @Test fun pairingNeedsBothPeopleAndTheRightCode() {
        val w = World().apply { boot() }
        val j0 = w.join(); w.host.offer(); j0.dial("ABCDEFGH"); assertEquals(LinkClient.Phase.FAILED, j0.phase)
        val o = w.host.offer()!!; val j = w.join(); j.dial(o.code); until("核对") { o.phase == LinkHost.Phase.CHECK && j.phase == LinkClient.Phase.CHECK }
        // 只有一边确认：没有记录
        assertEquals("", o.approve()); Thread.sleep(200); assertTrue(w.b.rows.isEmpty()); assertTrue(w.a.rows.isEmpty())
        j.end("本人说不一致"); until("另一边也结束") { o.phase == LinkHost.Phase.FAILED }; assertTrue(w.b.rows.isEmpty())
        val o2 = w.host.offer()!!; val j2 = w.join(); j2.dial(o2.code); until("核对") { o2.phase == LinkHost.Phase.CHECK && j2.phase == LinkClient.Phase.CHECK }
        assertTrue(j2.confirm()); Thread.sleep(200); assertTrue(w.b.rows.isEmpty()); w.host.cancelOffer(); until("取消") { j2.phase == LinkClient.Phase.FAILED }; assertTrue(w.a.rows.isEmpty())
        repeat(2) { w.host.offer() }; assertNull("一分钟最多五次", w.host.offer())
    }
}
