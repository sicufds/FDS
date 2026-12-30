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
        @Volatile var generation: Any = 0L
        /** 写步骤记录时插进来，用来卡在两步之间。 */
        @Volatile var saving: (StepLedger.Book) -> Unit = {}
        lateinit var host: LinkHost
        private var tags = emptyList<String>(); private var slot = ""; private val wires = java.util.concurrent.ConcurrentHashMap<String, Pair<(ByteArray) -> Unit, (String) -> Unit>>()
        private val relay = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }
        @Volatile var up = false; @Volatile var lag = 0L
        fun boot() {
            host = LinkHost(b.registry, { id -> StepLedger(object : StepLedger.Store { override fun load() = b.books[id] ?: StepLedger.Book(); override fun save(book: StepLedger.Book) { b.books[id] = book; saving(book) } }) }, object : LinkHost.Runner {
                override fun run(link: String, name: String, tool: String, args: JsonObject, stopped: () -> Boolean): LinkHost.Done { runs.incrementAndGet(); return act(tool, args, stopped) }
                override fun generation(link: String): Any = generation
            }, { "d".repeat(32) }, { "备用机" }, "M", "1.9", 31, { _, ok -> Plain(pinB, ok) }, { pinB }, random, System::currentTimeMillis) { forgot.add(it) }
            net()
        }
        fun net() { up = true; host.online(object : LinkHost.Net {
            override fun text(type: String, build: JsonObjectBuilder.() -> Unit) { val o = buildJsonObject(build); when (type) { "link_allow" -> tags = o["tags"]!!.jsonArray.map { it.jsonPrimitive.content }; "link_slot" -> { slot = o["slot"]!!.jsonPrimitive.content; host.slotReply(slot, true) } } }
            override fun bytes(b: ByteArray) { val f = LinkFrame.parse(b)!!; relay.execute { val w = wires[f.sid] ?: return@execute; if (f.type == LinkFrame.CLOSE) { wires.remove(f.sid); w.second("") } else { assertTrue(f.body.size <= LinkFrame.MAX); w.first(f.body) } } } }) }
        /** 中转站断开。 */
        fun cut() { up = false; host.offline(); relay.submit { wires.values.forEach { it.second("连接断开") }; wires.clear() }.get() }
        val dialer = object : LinkClient.Dialer { override fun dial(path: String, tag: String?, got: (ByteArray) -> Unit, gone: (String) -> Unit): LinkClient.Wire {
            if (!up) throw LinkClient.Offline("对方手机不在线")
            val pair = path.startsWith("/link-pair/"); if (pair) { if (path.substringAfterLast('/') != slot) throw LinkClient.Offline("配对码不对"); slot = "" }
            else if (LinkCode.tagHash(java.util.Base64.getUrlDecoder().decode(tag)) !in tags) throw LinkClient.Offline("未配对")
            val sid = LinkCode.encode(random(16)); wires[sid] = got to gone; host.frame(LinkFrame.pack(LinkFrame.OPEN, sid, byteArrayOf(if (pair) LinkFrame.PAIR else LinkFrame.DAILY)))
            return object : LinkClient.Wire { override fun send(b: ByteArray) { if (lag > 0) Thread.sleep(lag); if (wires.containsKey(sid)) host.frame(LinkFrame.pack(LinkFrame.DATA, sid, b)) }; override fun close() { if (wires.remove(sid) != null) host.frame(LinkFrame.pack(LinkFrame.CLOSE, sid)) } } } }
        val client = LinkClient(a.registry, { id -> StepCounter({ a.count[id] ?: 0 }) { a.count[id] = it } }, { a.tags[it] }, dialer, { _, _, ok -> Plain(pinA, ok) }, { "主力机" }, "N", "1.9", 35)
        fun join() = client.Joining("x", pinA, random, System::currentTimeMillis) { r, t -> a.tags[r.id] = t }
        fun pair(): String { val o = host.offer()!!; val j = join(); j.dial(o.code.lowercase()); until("核对码") { o.phase == LinkHost.Phase.CHECK && j.phase == LinkClient.Phase.CHECK }
            assertEquals(o.check, j.check); assertEquals("主力机（N）", o.who); assertTrue(j.confirm()); assertEquals("", o.approve()); until("配好") { j.phase == LinkClient.Phase.DONE && o.phase == LinkHost.Phase.DONE }
            return a.registry.all().single().id }
        fun call(id: String, tool: String = "fds", x: Int = 0, limit: Long = 20_000, stop: () -> Boolean = { false }) = client.call(id, tool, buildJsonObject { put("x", x) }, limit, stop)
    }

    @Test fun reverseInviteOnlyAfterBothConfirm() {
        val w = World().apply { boot() }; val back = World().apply { boot() }
        val o = w.host.offer()!!; val j = w.join(); j.dial(o.code)
        until("first") { j.phase == LinkClient.Phase.CHECK && o.phase == LinkHost.Phase.CHECK }
        val r = back.host.offer()!!
        assertFalse(j.confirm("bad")); assertTrue(j.confirm(r.code))
        assertNull(o.reverseCode); assertEquals("", o.approve())
        until("forward") { j.phase == LinkClient.Phase.DONE }
        val k = back.join(); k.dial(o.reverseCode!!)
        until("reverse") { k.phase == LinkClient.Phase.CHECK && r.phase == LinkHost.Phase.CHECK }
        assertEquals(r.check, k.check); assertTrue(back.b.rows.isEmpty())
        assertTrue(k.confirm()); assertEquals("", r.approve())
        until("both") { k.phase == LinkClient.Phase.DONE }
    }

    @Test fun pairThenRunStepsOnceEach() {
        val w = World().apply { boot() }; val id = w.pair()
        assertEquals("配好还没连过，不能执行", LinkRegistry.State.COMMITTING, w.b.rows.single().state)
        val r = w.call(id, x = 7); assertTrue(r.text, r.ok); assertEquals("fds {\"x\":7}", r.text); assertEquals(LinkRegistry.State.ACTIVE, w.b.rows.single().state)
        val pic = random(500_000); w.act = { _, _, _ -> LinkHost.Done(true, "图", java.util.Base64.getEncoder().encodeToString(pic), "image/png", setOf("SCREEN")) }
        w.call(id).let { assertArrayEquals(pic, it.image); assertEquals(listOf("SCREEN"), it.holds) }
        w.act = { _, _, _ -> LinkHost.Done(false, "用户已拒绝。") }; w.call(id).let { assertFalse(it.ok); assertEquals("FAILED", it.state); assertEquals("用户已拒绝。", it.text) }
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

    /** 发出去之前就说要停：一步都不发，对方什么都没做。 */
    @Test fun stoppingBeforeSendingSendsNothing() {
        val w = World().apply { boot() }; val id = w.pair(); w.call(id); val before = w.runs.get()
        assertEquals("CANCELLED", w.call(id) { true }.state); Thread.sleep(300); assertEquals(before, w.runs.get())
        var asked = 0; assertEquals("连上以后才要停的也一样", "CANCELLED", w.call(id) { asked++ > 0 }.state); Thread.sleep(300); assertEquals(before, w.runs.get())
        assertEquals("SUCCEEDED", w.call(id).state)
    }

    @Test fun stoppingReachesTheOtherPhone() {
        val w = World().apply { boot() }; val id = w.pair(); w.call(id)
        val inside = CountDownLatch(1); w.act = { _, _, s -> inside.countDown(); while (!s()) try { Thread.sleep(20) } catch (_: InterruptedException) { }; LinkHost.Done(false, "停了") }
        val r = w.call(id) { inside.count == 0L }; assertEquals("CANCELLED", r.state); assertTrue(r.text, "可能已生效" in r.text)
        w.act = { _, _, _ -> LinkHost.Done(true, "下一步") }; assertEquals("下一步", w.call(id).text)
        // 对方怎么都不停
        val free = CountDownLatch(1); w.act = { _, _, _ -> while (free.count > 0) try { free.await() } catch (_: InterruptedException) { }; LinkHost.Done(true, "") }
        val u = w.call(id, limit = 300); assertEquals("UNKNOWN", u.state); free.countDown()
    }

    @Test fun stoppingBetweenTheRecordAndTheWorkIsNeverCalledNotDone() {
        // 记录已写成「开始做了」、工具还没真正开始的那一下停下：不能说「没有执行」
        val w = World().apply { boot() }; val id = w.pair(); w.call(id)
        val written = CountDownLatch(1); val go = CountDownLatch(1); val started = AtomicInteger()
        w.saving = { b -> if (b.steps.last().state == StepLedger.State.RUNNING) { written.countDown(); go.await(5, TimeUnit.SECONDS) } }
        w.act = { _, _, s -> started.incrementAndGet(); val end = System.currentTimeMillis() + 3_000; while (!s() && System.currentTimeMillis() < end) try { Thread.sleep(10) } catch (_: InterruptedException) { }; LinkHost.Done(true, "动过了") }
        var got: LinkClient.Answer? = null; val t = Thread { got = w.call(id) { written.count == 0L } }.apply { start() }
        assertTrue(written.await(5, TimeUnit.SECONDS)); Thread.sleep(500); go.countDown(); t.join(12_000)
        assertEquals(1, started.get()); assertEquals("CANCELLED", got!!.state); assertTrue("做了一部分", got!!.partial); assertFalse(got!!.text, "没有执行" in got!!.text); assertTrue(got!!.unsure)
        assertTrue("记录里也要写明", w.b.books[id]!!.steps.last().partial)
    }

    @Test fun stoppingAfterTheWorkReportsWhatReallyHappened() {
        // 工具已经做完、结果还没写进记录时停下
        val w = World().apply { boot() }; val id = w.pair(); w.call(id)
        val written = CountDownLatch(1); val go = CountDownLatch(1)
        w.saving = { b -> if (b.steps.last().state == StepLedger.State.SUCCEEDED) { written.countDown(); go.await(5, TimeUnit.SECONDS) } }
        w.act = { _, _, _ -> LinkHost.Done(true, "转好了") }
        var got: LinkClient.Answer? = null; val t = Thread { got = w.call(id) { written.count == 0L } }.apply { start() }
        assertTrue(written.await(5, TimeUnit.SECONDS)); Thread.sleep(500); go.countDown(); t.join(12_000)
        assertEquals("SUCCEEDED", got!!.state); assertEquals("转好了", got!!.text); assertFalse(got!!.partial)
    }

    @Test fun stoppingAQueuedStepNeverRunsIt() {
        val w = World().apply { boot() }; val id = w.pair(); w.call(id); val before = w.runs.get()
        val busy = CountDownLatch(1); val go = CountDownLatch(1); w.act = { _, _, _ -> busy.countDown(); go.await(8, TimeUnit.SECONDS); LinkHost.Done(true, "") }
        val first = Thread { w.call(id) }.apply { start() }; assertTrue(busy.await(5, TimeUnit.SECONDS))
        val r = w.call(id, limit = 300); assertEquals("CANCELLED", r.state); assertFalse(r.partial); assertTrue(r.text, "未执行" in r.text)
        go.countDown(); first.join(8_000); Thread.sleep(200); assertEquals(before + 1, w.runs.get())
    }

    @Test fun anInterruptedWaitStillTellsTheOtherPhone() {
        val w = World().apply { boot() }; val id = w.pair(); w.call(id)
        val inside = CountDownLatch(1); w.act = { _, _, s -> inside.countDown(); while (!s()) try { Thread.sleep(20) } catch (_: InterruptedException) { }; LinkHost.Done(false, "") }
        var got: LinkClient.Answer? = null; var flag = false; val t = Thread { got = w.call(id); flag = Thread.currentThread().isInterrupted }.apply { start() }
        assertTrue(inside.await(5, TimeUnit.SECONDS)); Thread.sleep(300); t.interrupt(); t.join(10_000)
        assertEquals("CANCELLED", got!!.state); assertTrue(got!!.partial); assertTrue("中断要还给调用方", flag)
        // 断线期间被中断：说不清就说不清，不能冒出异常
        val again = CountDownLatch(1); w.act = { _, _, _ -> again.countDown(); try { Thread.sleep(20_000) } catch (_: InterruptedException) { }; LinkHost.Done(true, "") }
        val u = Thread { got = w.call(id) }.apply { start() }; assertTrue(again.await(5, TimeUnit.SECONDS)); w.cut(); Thread.sleep(200); u.interrupt(); u.join(15_000)
        assertEquals(LinkClient.LOST, got!!.state); assertTrue(got!!.unsure)
        // 还没发出去就被中断：没有步骤号，对方什么也没收到
        w.net(); val n = w.a.count[id]; val runs = w.runs.get()
        val v = Thread { Thread.currentThread().interrupt(); got = w.call(id) }.apply { start() }; v.join(10_000)
        assertEquals("CANCELLED", got!!.state); assertEquals(0L, got!!.seq); assertEquals(n, w.a.count[id]); assertEquals(runs, w.runs.get())
    }

    @Test fun marksArriveAndSilenceIsNotTakenAsClean() {
        val w = World().apply { boot() }; val id = w.pair()
        w.act = { _, _, _ -> LinkHost.Done(true, "干净") }; w.call(id).let { assertEquals(emptyList<String>(), it.holds); assertEquals(1L, it.seq) }
        w.act = { _, _, _ -> LinkHost.Done(true, "", holds = setOf("NOTIFICATION", "SCREEN")) }; assertEquals(setOf("NOTIFICATION", "SCREEN"), w.call(id).holds!!.toSet())
        w.act = { _, _, _ -> LinkHost.Done(true, "", holds = null) }; assertNull(w.call(id).holds)
        w.act = { _, _, _ -> throw IllegalStateException("x") }; w.call(id).let { assertEquals("FAILED", it.state); assertNull("出错时说不清带了什么", it.holds) }
        // 停下来的步骤也带着原来的标记
        val inside = CountDownLatch(1); w.act = { _, _, s -> inside.countDown(); while (!s()) try { Thread.sleep(20) } catch (_: InterruptedException) { }; LinkHost.Done(false, "验证码", holds = setOf("NOTIFICATION")) }
        w.call(id) { inside.count == 0L }.let { assertTrue(it.partial); assertEquals(listOf("NOTIFICATION"), it.holds) }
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
        assertTrue(inside.await(5, TimeUnit.SECONDS)); w.cut(); go.countDown(); Thread.sleep(300); w.generation = 0L to "临时权限到期"; w.net(); t.join(10_000)
        assertEquals("SUCCEEDED", got!!.state); assertTrue(got!!.text, "已过期" in got!!.text)
    }

    @Test fun stalledPairingClosesAndIgnoresLateReplies() {
        val w = World()
        var clock=0L
        val closed=CountDownLatch(1)
        lateinit var reply: (ByteArray)->Unit
        val dialer=object:LinkClient.Dialer {
            override fun dial(path:String,tag:String?,got:(ByteArray)->Unit,gone:(String)->Unit):LinkClient.Wire {
                reply=got
                return object:LinkClient.Wire {
                    override fun send(b:ByteArray) {}
                    override fun close(){ closed.countDown() }
                }
            }
        }
        val client=LinkClient(w.a.registry,{error("unused")},{null},dialer,
            {_,_,ok->Plain(w.pinA,ok)},{"a"},"m","v",35)
        val j=client.Joining("x",w.pinA,random,{clock}) {_,_->error("late save")}
        j.dial("ABCDEFGH")
        assertEquals(LinkClient.PairProgress.WAIT,j.progress)
        clock=19999; j.tick(); assertEquals(LinkClient.Phase.DIALING,j.phase)
        clock=20000; j.tick()
        assertTrue(closed.await(2,TimeUnit.SECONDS))
        reply(w.pinB)
        assertEquals(LinkClient.Phase.FAILED,j.phase)
        assertTrue(j.problem.contains("未响应"))
        assertTrue(w.a.rows.isEmpty())
        val k=client.Joining("x",w.pinA,random,{clock}) {_,_->error("unexpected save")}
        k.dial("ABCDEFGH")
        clock+=8000;reply(w.pinB)
        assertEquals(LinkClient.PairProgress.VERIFY,k.progress)
        clock+=20000; k.tick()
        assertEquals(LinkClient.Phase.FAILED,k.phase)
        assertTrue(k.problem.contains("核对信息"))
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
