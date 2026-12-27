package app.fds.relay.link

import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.*

/**
 * 被控端：接在本机到中转站的那条连接上，管配对和其他手机发来的步骤（docs/DEVICE-LINK.md）。
 * 这里只保证「是谁」和「最多做一次」；能不能做由 [Runner] 里的 Core 判断，和外部 AI 走同一套检查和弹窗。
 */
internal class LinkHost(
    private val registry: LinkRegistry,
    private val ledger: (String) -> StepLedger,
    private val runner: Runner,
    private val device: () -> String, private val name: () -> String, private val model: String, private val version: String, private val sdk: Int,
    private val pipe: (pairing: Boolean, accept: (ByteArray) -> Boolean) -> LinkPipe,
    private val myPin: () -> ByteArray,
    private val random: (Int) -> ByteArray, private val now: () -> Long,
    /** 配对被撤销后清掉它的权限。 */
    private val forget: (String) -> Unit
) {
    interface Net { fun text(type: String, build: JsonObjectBuilder.() -> Unit); fun bytes(b: ByteArray) }
    /** holds：结果里可能带有什么，空 = 确定没有，null = 说不清。 */
    class Done(val ok: Boolean, val text: String, val image: String? = null, val mime: String? = null, val holds: Set<String>? = emptySet())
    interface Runner {
        /** 在自己的线程里做，做完调用 done。stopped 变为 true 后应尽快返回。 */
        fun run(link: String, name: String, tool: String, args: JsonObject, stopped: () -> Boolean): Done
        /** 这个配对此刻的全部权限。和做完时不一样，结果就不再补交；临时权限到期也算。 */
        fun generation(link: String): Any
    }

    /** 通道、配对、发送都只在这一条线程上，不会互相等锁；撤销和发送也因此有先后。 */
    private val line = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "fds-link").apply { isDaemon = true } }
    @Volatile private var net: Net? = null
    private class Peer(val channel: LinkChannel, var firstDaily: Boolean) {
        var streamLast=System.nanoTime()
        var stream: ((ByteArray?) -> Unit)? = null
         @Volatile var link = ""; @Volatile var hello = false }
    private val peers = java.util.concurrent.ConcurrentHashMap<String, Peer>()

    // ---- 中转站 ----

    fun online(n: Net) { net = n; allow(); offer?.takeIf { it.phase == Phase.WAIT }?.let { o -> n.text("link_slot") { put("slot", LinkCode.slot(o.code)) } } }
    fun offline() { net = null; val all = peers.values.toList(); peers.clear(); line.execute { all.forEach { it.channel.close("连接断开") } } }
    /** 每次名单变化都告诉中转站，认不出的凭据连不进来。 */
    private fun allow() { net?.let { n -> try { n.text("link_allow") { put("tags", buildJsonArray { registry.all().mapNotNull { it.extra["tag"] }.forEach { add(it) } }) } } catch (_: Exception) { } } }
    fun slotReply(slot: String, ok: Boolean) { val o = offer ?: return; if (o.phase == Phase.WAIT && slot == LinkCode.slot(o.code)) if (ok) o.listed = true else o.end("中转站没有接受，过一分钟再试") }

    fun frame(b: ByteArray) { val f = LinkFrame.parse(b) ?: return; line.execute { try { handle(f) } catch (_: Exception) { shut(f.sid) } } }
    private fun shut(sid: String) { peers.remove(sid)?.channel?.close(); try { net?.bytes(LinkFrame.pack(LinkFrame.CLOSE, sid)) } catch (_: Exception) { } }
    private fun handle(f: LinkFrame.Frame) { when (f.type) {
        LinkFrame.CLOSE -> peers.remove(f.sid)?.channel?.close("对方断开")
        LinkFrame.DATA -> {
            val p = peers[f.sid] ?: return shut(f.sid)
            if (p.firstDaily) {
                p.firstDaily = false
                val n = net ?: return shut(f.sid)
                p.stream = debugStream?.invoke(f.body) { bytes ->
                    if (bytes == null) line.execute { if (peers[f.sid] === p) shut(f.sid) }
                    else {
                        line.submit {
                            check(net === n && peers[f.sid] === p)
                            n.bytes(LinkFrame.pack(LinkFrame.DATA, f.sid, bytes))
                        }.get(5, TimeUnit.SECONDS)
                    }
                }
                if (p.stream != null) return
            }
            if (p.stream != null) p.streamLast = System.nanoTime()
            p.stream?.invoke(f.body) ?: p.channel.receive(f.body)
        }
        LinkFrame.OPEN -> open(f.sid, f.body.singleOrNull())
    } }
    private fun open(sid: String, kind: Byte?) {
        if (peers.size >= 4 || peers.containsKey(sid)) return shut(sid)
        val pairing = kind == LinkFrame.PAIR; val o = offer
        if (pairing && (o == null || !o.take()) || !pairing && kind != LinkFrame.DAILY) return shut(sid)
        val p = pipe(pairing) { pin -> if (pairing) o!!.phase == Phase.WAIT else LinkCode.encode(pin).let { k -> registry.all().any { it.pin == k } } }
        val ch = LinkChannel(p, pairing) { b -> net?.bytes(LinkFrame.pack(LinkFrame.DATA, sid, b)) ?: throw LinkTls.Closed("连接断开") }
        val peer = Peer(ch, !pairing); peers[sid] = peer
        if (pairing) o!!.attach(ch) else {
            ch.ready = { pin -> val row = registry.arrive(LinkCode.encode(pin)); if (row == null) ch.close("不认识的设备") else {
                peer.link = row.id; peers.entries.filter { it.value !== peer && it.value.link == row.id }.forEach { (s, _) -> line.execute { shut(s) } }
                ch.say("hello") { hello() } } }
            ch.got = { m -> if (peer.link.isEmpty()) ch.close("没有核对身份") else message(peer, m) }
        }
        val was = ch.gone; ch.gone = { w -> peer.stream?.invoke(null); was(w); line.execute { shut(sid) } }
        // 迟迟不完成握手、长时间没有动静都断开；控制端要用时会重新连
        val watch = arrayOfNulls<java.util.concurrent.ScheduledFuture<*>>(1); val began = System.nanoTime()
        watch[0] = line.scheduleWithFixedDelay({ val t = System.nanoTime(); if (ch.dead) watch[0]?.cancel(false)
            else if (peer.stream != null) { if (t - peer.streamLast > 90_000_000_000L) ch.close("中转通道超时") }
            else if (ch.peer == null && t - began > 15_000_000_000L || t - ch.last > IDLE_NS && !busy(peer.link)) ch.close("长时间没有动静") }, 5, 5, TimeUnit.SECONDS)
        ch.start()
    }
    private fun JsonObjectBuilder.hello() { put("proto", 1); put("fds", version.take(40)); put("sdk", sdk); put("max_message", LinkWire.MAX); put("max_inflight", StepLedger.MAX_LIVE); put("features", buildJsonArray { add("image") }) }

    // ---- 步骤 ----

    /** 一步在本机走到哪了。「没有执行」只能由 QUEUED 得出，不从线程在不在推断。 */
    private enum class At { QUEUED, RUNNING, STOPPING, ENDED }
    /** at 和 thread 只在持有这个对象的锁时读写，两者总是一起变。 */
    private class Job(val seq: Long) { @Volatile var stop = false; @Volatile var over = false; var at = At.QUEUED; var thread: Thread? = null }
    private class Kept(val at: Long, val generation: Any, val message: LinkWire.Message)
    /** 每个配对一条线程，一步一步做；结果正文只放内存。 */
    private inner class Desk(val id: String) {
        val book = ledger(id); val jobs = java.util.concurrent.ConcurrentHashMap<Long, Job>(); private val kept = LinkedHashMap<Long, Kept>()
        val work = Executors.newSingleThreadExecutor { r -> Thread(r, "fds-link-work").apply { isDaemon = true } }
        @Synchronized fun keep(seq: Long, m: LinkWire.Message) { kept[seq] = Kept(now(), runner.generation(id), m); while (kept.size > 8) kept.remove(kept.keys.first()) }
        @Synchronized fun kept(seq: Long): LinkWire.Message? { kept.values.removeAll { now() - it.at !in 0..KEEP_MS }; return kept[seq]?.takeIf { it.generation == runner.generation(id) }?.message }
    }
    private val desks = java.util.concurrent.ConcurrentHashMap<String, Desk>()
    private fun desk(id: String) = desks.computeIfAbsent(id) { Desk(it) }
    private fun busy(id: String) = desks[id]?.jobs?.values?.any { !it.over } == true

    /** 交给这个配对现在用的通道；配对已撤销就不交。 */
    private fun tell(id: String, m: LinkWire.Message) = line.execute { if (registry.active(id) != null) peers.values.firstOrNull { it.link == id && it.hello && !it.channel.dead }?.channel?.say(m) }
    private fun outcome(seq: Long, state: String, text: String, d: Done? = null, partial: Boolean = false) = LinkWire.message("result") {
        put("seq", seq); put("state", state); put("text", text.take(200_000)); if (partial) put("partial", true)
        if (d != null) { if (d.ok && d.image != null && d.mime != null && d.image.length <= 900_000) { put("image", d.image); put("mime", d.mime) }
        }
        // 空清单 = 确定没有。说不清时不写，对方会按什么都可能有处理
        (if (d == null) emptySet() else d.holds)?.let { h -> put("holds", buildJsonArray { h.take(32).forEach { add(it) } }) } }

    private fun message(p: Peer, m: LinkWire.Message) {
        if (!p.hello) { if (m.type != "hello") return p.channel.close("没有先打招呼"); if (m.long("proto") != 1L) return p.channel.close("两台手机的 FDS 版本不能互通，请都更新到最新"); p.hello = true; return }
        val id = p.link
        if (registry.active(id) == null) { p.channel.say("revoked"); return p.channel.close("配对已撤销") }
        val d = try { desk(id) } catch (_: Exception) { return p.channel.close("这台手机上的步骤记录损坏，需要重新配对") }
        when (m.type) {
            "ping" -> {}
            "tools" -> d.work.execute { val r = runner.run(id, title(id), "fds_tools", JsonObject(emptyMap())) { false }; tell(id, LinkWire.message("tool_list") { put("text", r.text.take(200_000)) }) }
            "status" -> report(d, m.long("seq")!!)
            "stop" -> if (m.flag("all")) stopAll(d) else stop(d, m.long("seq")!!)
            "call" -> { val seq = m.long("seq")!!; val tool = m.text("tool")!!; val args = m.body["args"] as JsonObject
                when (d.book.admit(seq, StepLedger.digest(tool, args))) {
                    StepLedger.Admit.Fresh -> start(d, seq, tool, args)
                    is StepLedger.Admit.Known -> report(d, seq)
                    StepLedger.Admit.Expired -> tell(id, outcome(seq, "EXPIRED", "这一步太旧，没有执行。"))
                    StepLedger.Admit.Conflict -> p.channel.close("同一个步骤号换了内容")
                    StepLedger.Admit.Refused -> tell(id, outcome(seq, "FAILED", "那台手机正忙，或步骤记录写不进去，这一步没有执行。"))
                } }
            else -> p.channel.close("不该出现的消息")
        }
    }
    private fun report(d: Desk, seq: Long) {
        // 还没收尾完：记录可能已经写成做完，结果却还没放好。这时只说还在进行，结果随后就到
        if (d.jobs.containsKey(seq)) return tell(d.id, LinkWire.message("progress") { put("seq", seq); put("state", StepLedger.State.RUNNING.name) })
        val s = d.book.find(seq)
        tell(d.id, when {
            s == null -> outcome(seq, "EXPIRED", if (d.book.expired(seq)) "这一步的记录已经清理。" else "那台手机没有收到这一步，没有执行。")
            !s.state.over -> LinkWire.message("progress") { put("seq", seq); put("state", s.state.name) }
            else -> d.kept(seq) ?: outcome(seq, s.state.name, when (s.state) { StepLedger.State.SUCCEEDED -> "已经做完，但结果已过期。需要的话重新看一下那台手机。"
                StepLedger.State.UNKNOWN -> UNKNOWN; StepLedger.State.CANCELLED -> "已取消。"; else -> "没有成功，原因已过期。" }, partial = s.partial)
        })
    }
    private fun start(d: Desk, seq: Long, tool: String, args: JsonObject) {
        val j = Job(seq); d.jobs[seq] = j
        d.work.execute {
            // 先写下「开始做了」再动手；写不进去就不做。停止要么在这之前到，要么看得到正在执行的线程
            val no = synchronized(j) { when {
                j.at != At.QUEUED -> return@execute
                registry.active(d.id) == null -> "已取消，没有执行。"
                !d.book.move(seq, StepLedger.State.RUNNING) -> "步骤记录写不进去，没有执行。"
                else -> { j.at = At.RUNNING; j.thread = Thread.currentThread(); null }
            }.also { if (it != null) j.at = At.ENDED } }
            if (no != null) return@execute finish(d, j, StepLedger.State.CANCELLED, Done(false, no), false)
            tell(d.id, LinkWire.message("progress") { put("seq", seq); put("state", "RUNNING") })
            val r = try { runner.run(d.id, title(d.id), tool, args) { j.stop || registry.active(d.id) == null } } catch (e: Exception) { Done(false, "执行出错：" + (e.message ?: e.javaClass.simpleName).take(120), holds = null) }
            // 从这里起停止不再生效，照实报做完的结果
            val halted = synchronized(j) { (j.at == At.STOPPING).also { j.at = At.ENDED; j.thread = null; Thread.interrupted() } }
            finish(d, j, if (halted) StepLedger.State.CANCELLED else if (r.ok) StepLedger.State.SUCCEEDED else StepLedger.State.FAILED, if (halted) Done(false, "已停止，之前的动作可能已经生效。\n" + r.text.take(2000), holds = r.holds) else r, halted)
        }
    }
    private fun finish(d: Desk, j: Job, state: StepLedger.State, r: Done, partial: Boolean) {
        synchronized(j) { if (j.over) return; j.over = true }
        d.book.move(j.seq, state, partial)
        val m = outcome(j.seq, state.name, r.text, r, partial); d.keep(j.seq, m); d.jobs.remove(j.seq); tell(d.id, m)
    }
    private fun stop(d: Desk, seq: Long) {
        val j = d.jobs[seq] ?: return report(d, seq)
        val was = synchronized(j) { j.at.also { when (it) {
            At.QUEUED -> { j.stop = true; j.at = At.ENDED }
            At.RUNNING -> { j.stop = true; j.at = At.STOPPING; j.thread?.interrupt() }
            At.STOPPING, At.ENDED -> {}
        } } }
        if (was == At.QUEUED) return finish(d, j, StepLedger.State.CANCELLED, Done(false, "已取消，没有执行。"), false)
        // 已经在停，或刚好做完：结果马上会报过去
        if (was != At.RUNNING) return report(d, seq)
        line.schedule({ finish(d, j, StepLedger.State.UNKNOWN, Done(false, UNKNOWN), true) }, STOP_MS, TimeUnit.MILLISECONDS)
    }
    private fun stopAll(d: Desk) = d.jobs.keys.sortedDescending().forEach { stop(d, it) }

    // ---- 本机操作 ----

    fun title(id: String) = registry.all().firstOrNull { it.id == id }?.name ?: "另一台手机"
    fun rows() = registry.all()
    fun connected(id: String) = peers.values.any { it.link == id && it.hello && !it.channel.dead }
    fun revoke(id: String) = here {
        val live = peers.values.filter { it.link == id }
        registry.remove(id)
        desks.remove(id)?.let { d -> stopAll(d); d.work.shutdown() }
        live.forEach { it.channel.say("revoked"); it.channel.close("配对已撤销") }
        forget(id); allow()
    }
    private fun <T> here(block: () -> T): T = try { line.submit(java.util.concurrent.Callable { block() }).get(5, TimeUnit.SECONDS) } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }

    // ---- 配对 ----

    enum class Phase { WAIT, CHECK, DONE, FAILED }
    /** 一次配对。界面隔一会儿看一眼这里的字段。 */
    inner class Offer(val code: String) {
        @Volatile var phase = Phase.WAIT; private set
        @Volatile var listed = false
        private var pendingReverse: String? = null
        val reverseCode: String? get() = if (phase == Phase.DONE) pendingReverse else null
        @Volatile var problem = ""; private set
        @Volatile var check = ""; private set
        /** 对方自己报的，没有核实。 */
        @Volatile var who = ""; private set
        val until = now() + LinkPairing.LIMIT_MS
        private var taken = false; private var channel: LinkChannel? = null; private var side: LinkPairing.Executor? = null; private var pin = ""

        @Synchronized fun take(): Boolean = if (taken || phase != Phase.WAIT || now() > until) false else { taken = true; true }
        @Synchronized fun attach(ch: LinkChannel) { channel = ch
            ch.ready = { p -> side = LinkPairing.Executor(p, myPin(), random, now); pin = LinkCode.encode(p) }
            ch.got = { m -> step(ch, m) }
            ch.gone = { w -> if (phase == Phase.WAIT || phase == Phase.CHECK) end(w.ifEmpty { LinkPairing.End.DISCONNECTED.text }) } }
        private fun raw(s: String?) = java.util.Base64.getUrlDecoder().decode(s)
        @Synchronized private fun step(ch: LinkChannel, m: LinkWire.Message) {
            val e = side ?: return ch.close("顺序不对")
            val ok = when (m.type) {
                "pair1" -> { who = clean(m.text("name")) + "（" + clean(m.text("model")) + "）"; title = clean(m.text("name"))
                    e.promise(raw(m.text("commit")))?.let { n -> ch.say("pair2") { put("name", name().take(80)); put("n", LinkCode.encode(n)) } } == true }
                "pair3" -> e.reveal(raw(m.text("n"))).also { if (it) { check = e.check!!; phase = Phase.CHECK } }
                "confirm" -> e.peerConfirmed().also { if (it) { pendingReverse = m.text("reverse"); settle() } }
                else -> false
            }
            if (!ok) { end(e.end?.text ?: "对方的配对信息不正确，已取消"); ch.close() }
        }
        private var title = ""
        /** 只能由本机的确认页调用：本人核对过两边的数字一致。返回空 = 成功；对方还没点时会接着等。 */
        fun approve(): String = here {
            if (phase != Phase.CHECK) problem.ifEmpty { "这次配对已经结束" }
            else if (side?.approve() != true) { end(side?.end?.text ?: "已取消"); problem }
            else { settle(); if (phase == Phase.FAILED) problem else "" }
        }
        private fun settle() {
            val id = LinkCode.encode(random(32)); val tag = random(32); val ch = channel ?: return
            if (side?.finish { registry.commit(id, pin, title.ifEmpty { "另一台手机" }, mapOf("tag" to LinkCode.tagHash(tag))) } == true) {
                allow(); phase = Phase.DONE; ch.say("linked") { put("link", id); put("tag", LinkCode.encode(tag)); put("device", device()) }
            } else side?.end?.let { end(it.text); ch.close() }
        }
        @Synchronized fun end(why: String) { if (phase == Phase.DONE || phase == Phase.FAILED) return; phase = Phase.FAILED; problem = why; channel?.let { c -> line.execute { c.close() } } }
        fun tick() { if (phase in setOf(Phase.WAIT, Phase.CHECK) && now() > until + if (phase == Phase.CHECK) LinkPairing.LIMIT_MS else 0) end(LinkPairing.End.EXPIRED.text) }
    }
    @Volatile var offer: Offer? = null
        private set
    private val tries = ArrayList<Long>()
    /** 换一个新的配对码，旧的作废。返回空 = 现在不能配对。 */
    @Synchronized fun offer(): Offer? {
        val n = net ?: return null; tries.removeAll { now() - it !in 0..60_000 }; if (tries.size >= 5) return null; tries.add(now())
        offer?.end("已取消"); val o = Offer(LinkCode.newCode(random)); offer = o; n.text("link_slot") { put("slot", LinkCode.slot(o.code)) }; return o
    }
    @Synchronized fun cancelOffer() { offer?.end("已取消"); offer = null }

    companion object {
        // Null in normal builds. A debug stream owns its session and never dispatches tools.
        @Volatile internal var debugStream: ((ByteArray, (ByteArray?) -> Unit) -> ((ByteArray?) -> Unit)?)? = null
        private const val IDLE_NS = 300_000_000_000L
        private const val KEEP_MS = 600_000L
        private const val STOP_MS = 5_000L
        const val UNKNOWN = "不知道这一步有没有做完，请到那台手机上看一下，不要直接重做。"
        fun clean(s: String?) = s.orEmpty().filter { !it.isISOControl() && it.category != CharCategory.FORMAT }.trim().take(40)
    }
}
