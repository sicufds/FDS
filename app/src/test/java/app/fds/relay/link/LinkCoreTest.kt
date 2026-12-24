package app.fds.relay.link

import java.util.Random
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class LinkCoreTest {
    private val rnd = Random(20261223)
    private fun bytes(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }
    private var time = 1_000L
    private fun a(pinA: ByteArray, pinB: ByteArray) = LinkPairing.Controller(pinA, pinB, ::bytes) { time }
    private fun b(pinA: ByteArray, pinB: ByteArray) = LinkPairing.Executor(pinA, pinB, ::bytes) { time }

    @Test fun honestPairingShowsTheSameNumberAndNeedsBothPeople() {
        val pa = bytes(32); val pb = bytes(32); val a = a(pa, pb); val b = b(pa, pb)
        val nB = b.promise(a.commit()!!)!!
        assertNull("no number before both sides contributed", b.check)
        assertTrue(b.reveal(a.reveal(nB)!!))
        assertEquals(a.check, b.check); assertTrue(Regex("[0-9]{6}").matches(a.check!!))
        var saved = 0
        assertFalse(b.finish { saved++ }); assertTrue(a.confirm()); assertTrue(b.peerConfirmed()); assertFalse("this phone has not agreed", b.finish { saved++ })
        assertTrue(b.approve()); assertTrue(b.finish { saved++ }); assertFalse("only once", b.finish { saved++ })
        assertTrue(a.linked()); assertEquals(1, saved)
    }

    /** 中转站夹在中间，对两边各冒充一方：两台手机看到的数字不同。 */
    @Test fun aRelayInTheMiddleCannotMakeTheNumbersMatch() {
        var same = 0
        repeat(5_000) {
            val pa = bytes(32); val pb = bytes(32); val pm = bytes(32)
            val a = a(pa, pm); val b = b(pm, pb)
            a.commit()!!
            val mine = LinkPairing.Controller(pm, pb, ::bytes) { time }
            val nB = b.promise(mine.commit()!!)!!
            // 把 B 的随机数原样转给 A，拿到 nA 时自己对 B 的承诺已经定了
            a.reveal(nB)!!; assertTrue(b.reveal(mine.reveal(nB)!!))
            if (a.check == b.check) same++
        }
        assertTrue("$same", same <= 1)
        // 承诺之后才换随机数：B 立即断开
        val pb = bytes(32); val pm = bytes(32); val b = b(pm, pb)
        b.promise(LinkCode.commit(bytes(32), pm, pb)); assertFalse(b.reveal(bytes(32))); assertEquals(LinkPairing.End.PROTOCOL, b.end); assertFalse(b.approve())
    }

    @Test fun wrongOrderLateOrRefusedPairingLeavesNothing() {
        val pa = bytes(32); val pb = bytes(32)
        a(pa, pb).let { assertNull(it.reveal(bytes(32))); assertNull("dead after an error", it.commit()) }
        a(pa, pb).let { it.commit(); it.reveal(bytes(32)); assertFalse("not agreed here", it.linked()); assertEquals(LinkPairing.End.PROTOCOL, it.end) }
        b(pa, pb).let { assertFalse(it.reveal(bytes(32))); assertFalse(it.peerConfirmed()) }
        fun ready(): LinkPairing.Executor { val a = a(pa, pb); val b = b(pa, pb); b.reveal(a.reveal(b.promise(a.commit()!!)!!)!!); b.peerConfirmed(); b.approve(); return b }
        ready().let { it.stop(LinkPairing.End.MISMATCH); assertFalse(it.finish { fail() }) }
        ready().let { assertFalse(it.finish { error("disk") }); assertEquals(LinkPairing.End.STORAGE, it.end) }
        ready().let { time += LinkPairing.LIMIT_MS; assertFalse(it.finish { fail() }); assertEquals(LinkPairing.End.EXPIRED, it.end) }
    }

    @Test fun codesTolerateSpacesAndSlotsHideThem() {
        val c = LinkCode.newCode(::bytes); assertEquals(8, c.length)
        assertEquals(c, LinkCode.normal(" " + c.take(4).lowercase() + "-" + c.drop(4) + " ")); assertNull(LinkCode.normal("ABCDEFG1")); assertNull(LinkCode.normal("ABC"))
        assertEquals(43, LinkCode.slot(c).length); assertFalse(LinkCode.slot(c).contains(c)); assertEquals("382 716", LinkCode.pretty("382716"))
        // 算法固定下来：改了这里，新旧版本就配不上
        assertEquals("539655", LinkCode.check(ByteArray(32) { 1 }, ByteArray(32) { 2 }, ByteArray(32) { 3 }, ByteArray(32) { 4 }))
    }

    private class Disk : StepLedger.Store {
        var book = StepLedger.Book(); var fail = false; var writes = 0
        override fun load() = book
        override fun save(book: StepLedger.Book) { check(!fail) { "disk" }; writes++; this.book = book }
    }

    @Test fun aStepNeverRunsTwiceEvenAfterRestartOrCleanup() {
        val disk = Disk(); val runs = HashMap<Long, Int>()
        fun ask(l: StepLedger, seq: Long, digest: String = "d$seq") = l.admit(seq, digest).also {
            if (it == StepLedger.Admit.Fresh && l.move(seq, StepLedger.State.RUNNING)) { runs.merge(seq, 1, Int::plus); l.move(seq, StepLedger.State.SUCCEEDED) } }
        var l = StepLedger(disk)
        assertEquals(StepLedger.Admit.Fresh, ask(l, 1)); assertTrue(ask(l, 1) is StepLedger.Admit.Known); assertEquals(StepLedger.Admit.Conflict, ask(l, 1, "other"))
        l = StepLedger(disk); assertTrue(ask(l, 1) is StepLedger.Admit.Known)
        for (s in 2L..400L) assertEquals(StepLedger.Admit.Fresh, ask(l, s))
        assertTrue(disk.book.steps.size <= StepLedger.KEEP); assertTrue(disk.book.floor > 1)
        l = StepLedger(disk)
        for (s in 1L..400L) ask(l, s)
        assertEquals(StepLedger.Admit.Expired, l.admit(1, "d1"))
        assertEquals(400, runs.size); assertTrue(runs.values.all { it == 1 })
    }

    @Test fun restartTellsNotRunFromUnknown() {
        val disk = Disk(); val l = StepLedger(disk); val S = StepLedger.State.values().associateBy { it.name }
        l.admit(1, "a"); l.move(1, S["RUNNING"]!!); l.admit(2, "b"); l.move(2, S["APPROVAL"]!!)
        assertEquals("two at a time", StepLedger.Admit.Refused, l.admit(3, "c"))
        val again = StepLedger(disk)
        assertEquals(S["UNKNOWN"], again.find(1)!!.state); assertEquals(S["CANCELLED"], again.find(2)!!.state)
        // 取消之后才到的批准不能让它恢复
        assertFalse(again.move(2, S["RUNNING"]!!)); assertFalse(again.move(1, S["RUNNING"]!!))
        assertTrue(again.live().isEmpty())
    }

    @Test fun nothingRunsWhenTheRecordCannotBeWritten() {
        val disk = Disk(); val l = StepLedger(disk)
        l.admit(1, "a"); disk.fail = true
        assertFalse(l.move(1, StepLedger.State.RUNNING)); assertEquals(StepLedger.Admit.Refused, l.admit(2, "b"))
        disk.fail = false; val m = StepLedger(disk); m.admit(5, "x"); assertTrue(m.move(5, StepLedger.State.RUNNING)); disk.fail = true
        assertTrue("reported truthfully now", m.move(5, StepLedger.State.SUCCEEDED)); assertEquals(StepLedger.State.SUCCEEDED, m.find(5)!!.state)
        disk.fail = false; assertEquals("unknown after a restart", StepLedger.State.UNKNOWN, StepLedger(disk).find(5)!!.state)
        var saved = 7L; val c = StepCounter({ saved }) { if (it == 9L) error("disk"); saved = it }
        assertEquals(8L, c.next()); assertThrows(IllegalStateException::class.java) { c.next() }; assertEquals(8L, saved)
    }

    @Test fun digestIgnoresKeyOrderButNotContent() {
        fun d(s: String) = StepLedger.digest("screen.tap", Json.parseToJsonElement(s).jsonObject)
        assertEquals(d("""{"x":1,"y":{"b":2,"a":[1,2]}}"""), d("""{"y":{"a":[1,2],"b":2},"x":1}"""))
        assertNotEquals(d("""{"x":1}"""), d("""{"x":"1"}""")); assertNotEquals(d("""{"x":[1,2]}"""), d("""{"x":[2,1]}"""))
    }

    private class Rows : LinkRegistry.Store { var rows = emptyList<LinkRegistry.Row>(); override fun load() = rows; override fun save(rows: List<LinkRegistry.Row>) { this.rows = rows } }

    @Test fun aRecordWorksOnlyAfterTheOtherPhoneReallyConnects() {
        var wall = 1_000_000L; val disk = Rows(); val r = LinkRegistry(disk) { wall }
        r.commit("l1", "p1", "主力机"); assertNull("not usable yet", r.active("l1"))
        assertNull(r.arrive("someone else")); assertEquals(LinkRegistry.State.ACTIVE, LinkRegistry(disk) { wall }.arrive("p1")!!.state)
        val s = LinkRegistry(disk) { wall }; assertNotNull(s.active("l1")); s.remove("l1"); assertNull(s.active("l1")); assertNull(s.arrive("p1"))
        s.commit("l2", "p2", "x"); wall += LinkRegistry.COMMIT_MS + 1; assertNull("too late", s.arrive("p2")); assertTrue(s.all().isEmpty())
        s.commit("l3", "p3", "x"); s.arrive("p3"); wall += LinkRegistry.IDLE_MS + 1; assertNull("unused for a month", s.active("l3"))
        s.commit("l4", "p4", "x"); assertThrows(IllegalStateException::class.java) { s.commit("l5", "p4", "x") }
    }

    @Test fun messagesAreStrict() {
        val m = LinkWire.message("call") { put("seq", 3); put("tool", "screen.read"); put("args", JsonObject(emptyMap())) }
        val raw = LinkWire.encode(m); val r = LinkWire.Reader(false)
        assertTrue(r.feed(raw.copyOf(5)).isEmpty()); val got = r.feed(raw.copyOfRange(5, raw.size) + LinkWire.encode(LinkWire.message("ping")))
        assertEquals(listOf("call", "ping"), got.map { it.type }); assertEquals(3L, got[0].long("seq")); assertFalse(got[0].toString().contains("screen.read"))
        fun bad(json: String, pairing: Boolean = false) { val b = json.toByteArray(); val x = LinkWire.Reader(pairing)
            assertThrows(json.take(80), LinkWire.Bad::class.java) { x.feed(java.nio.ByteBuffer.allocate(4 + b.size).putInt(b.size).put(b).array()) }
            assertThrows(LinkWire.Bad::class.java) { x.feed(raw) } }
        bad("""{"type":"approve","seq":1}"""); bad("""{"type":"call","seq":0,"tool":"a","args":{}}"""); bad("""{"type":"call","seq":"1","tool":"a","args":{}}""")
        bad("""{"type":"call","seq":1,"tool":"a","args":{},"approved":true}"""); bad("""{"type":"status"}"""); bad("[]"); bad("nonsense"); bad("""{"type":"stop","seq":1,"all":true}"""); bad("""{"type":"stop"}""")
        bad("""{"type":"confirm"}"""); bad("""{"type":"call","seq":1,"tool":"a","args":{}}""", pairing = true); bad("[".repeat(5_000) + "]".repeat(5_000))
        bad("""{"type":"result","seq":1,"state":"SUCCEEDED","text":"","image":"QQ==","mime":"image/png","withheld":true}""")
        bad("""{"type":"result","seq":1,"state":"FAILED","text":"","image":"QQ==","mime":"image/png"}"""); bad("""{"type":"result","seq":1,"state":"SUCCEEDED","text":"","image":"QQ==","mime":"image/svg+xml"}""")
        assertThrows(LinkWire.Bad::class.java) { LinkWire.Reader(false).feed(java.nio.ByteBuffer.allocate(4).putInt(LinkWire.MAX + 1).array()) }
    }
}
