package app.fds.relay.link

import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.*

/**
 * 控制端：把一步交给另一台手机，等它做完。断线后只查询，不重做（docs/DEVICE-LINK.md 6.1）。
 * [Dialer] 负责真正的网络连接，测试里换成内存里的。
 */
internal class LinkClient(
    private val registry: LinkRegistry, private val counter: (String) -> StepCounter, private val tag: (String) -> String?,
    private val dialer: Dialer, private val pipe: (alias: String, pairing: Boolean, accept: (ByteArray) -> Boolean) -> LinkPipe,
    private val name: () -> String, private val model: String, private val version: String, private val sdk: Int
) {
    interface Wire { fun send(b: ByteArray); fun close() }
    interface Dialer {
        /** 返回之前必须已经连上；连不上抛出 [Offline]。got、gone 可能来自别的线程。 */
        fun dial(path: String, tag: String?, got: (ByteArray) -> Unit, gone: (String) -> Unit): Wire
    }
    class Offline(message: String) : Exception(message)
    /**
     * state 用 [StepLedger.State] 的名字，另有 EXPIRED 和 LOST（断线后一直没联系上）。
     * partial：做到一半被停下，之前的动作可能已经生效。holds 为空 = 那台手机没有说明，按什么都可能有处理。seq 为 0 = 没有发出去。
     */
    class Answer(val state: String, val text: String, val image: ByteArray? = null, val mime: String? = null, val holds: List<String>? = emptyList(), val partial: Boolean = false, val seq: Long = 0) {
        val ok get() = state == StepLedger.State.SUCCEEDED.name
        /** 不能确定做没做完，或只做了一部分。 */
        val unsure get() = partial || state == LOST || state == StepLedger.State.UNKNOWN.name || state == StepLedger.State.RUNNING.name
    }

    private inner class Line(val row: LinkRegistry.Row) {
        val bell = Object(); val answers = HashMap<Long, Answer>(); val seen = HashMap<Long, String>(); var tools: String? = null
        var ready = false; var over: String? = null; var images = false
        lateinit var wire: Wire; lateinit var channel: LinkChannel
        val usable get() = ready && over == null
        fun end(why: String) = synchronized(bell) { if (over == null) over = why.ifEmpty { "连接断开" }; bell.notifyAll() }
        fun open(): Line {
            val pin = row.pin; val alias = row.extra.getValue("alias")
            val early = ArrayList<ByteArray>(); var set = false
            channel = LinkChannel(pipe(alias, false) { LinkCode.encode(it) == pin }, false) { wire.send(it) }
            channel.ready = { channel.say("hello") { put("proto", 1); put("fds", version.take(40)); put("sdk", sdk); put("max_message", LinkWire.MAX); put("max_inflight", 1); put("features", buildJsonArray { add("image") }) } }
            channel.got = { m -> message(m) }
            channel.gone = { w -> end(w); try { wire.close() } catch (_: Exception) { } }
            val w = dialer.dial("/link/" + row.extra.getValue("device"), tag(row.id) ?: throw Offline("该设备的配对信息已丢失，请重新配对"),
                { b -> val now = synchronized(early) { if (!set) { early.add(b); false } else true }; if (now) channel.receive(b) }, { why -> channel.close(why); end(why) })
            wire = w; channel.start()
            // 连上之后、准备好之前收到的，按顺序补进去
            synchronized(early) { early.forEach(channel::receive); set = true }
            try { synchronized(bell) { val until = System.nanoTime() + 15_000_000_000L; while (!ready && over == null) { val left = (until - System.nanoTime()) / 1_000_000; if (left <= 0) break; bell.wait(left) } } }
            catch (e: InterruptedException) { channel.close("已停止"); throw e }
            if (!usable) { val why = over ?: "对方手机未响应"; channel.close(why); throw Offline(why) }
            registry.arrive(pin); return this
        }
        private fun message(m: LinkWire.Message) = synchronized(bell) {
            when (m.type) {
                "hello" -> if (m.long("proto") == 1L) { ready = true; images = (m.body["features"] as? JsonArray)?.contains(JsonPrimitive("image")) == true } else { over = "两台手机的 FDS 版本不能互通，请都更新到最新" }
                "progress" -> seen[m.long("seq")!!] = m.text("state")!!
                "tool_list" -> tools = m.text("text")
                "revoked" -> over = "对方手机已撤销配对，请重新配对"
                "result" -> answers[m.long("seq")!!] = Answer(m.text("state")!!, (if (m.flag("withheld")) "结果被扣留。" else "") + m.text("text")!!,
                    m.text("image")?.let { java.util.Base64.getMimeDecoder().decode(it) }, m.text("mime"), (m.body["holds"] as? JsonArray)?.map { (it as JsonPrimitive).content }, m.flag("partial"), m.long("seq")!!)
                "ping" -> {}
                else -> over = "对方发来了不该出现的消息"
            }
            bell.notifyAll()
        }
    }
    private val lines = HashMap<String, Line>()
    /** 一台设备同时只有一条连接。 */
    private fun line(id: String): Line = synchronized(lines) { lines[id]?.takeIf { it.usable } }
        ?: synchronized(gate(id)) { synchronized(lines) { lines[id]?.takeIf { it.usable } } ?: Line(registry.all().firstOrNull { it.id == id } ?: throw Offline("该设备已不在列表中")).open().also { l -> synchronized(lines) { lines[id] = l } } }
    private val gates = HashMap<String, Any>()
    private fun gate(id: String) = synchronized(gates) { gates.getOrPut(id) { Any() } }

    fun connected(id: String) = synchronized(lines) { lines[id]?.usable == true }
    /** 用完了就断开，不一直占着。 */
    fun rest(idleMs: Long = 180_000) { synchronized(lines) { lines.entries.filter { (_, l) -> !l.usable || System.nanoTime() - l.channel.last > idleMs * 1_000_000 }.also { x -> x.forEach { lines.remove(it.key) } } }.forEach { it.value.channel.close() } }
    fun drop(id: String) { synchronized(lines) { lines.remove(id) }?.channel?.close() }
    /** 试着连一次。返回空 = 连得上。 */
    fun check(id: String): String = try { line(id); "" } catch (e: Offline) { e.message.orEmpty() }

    /**
     * 做一步并等结果，只能在后台线程调用。stopped 变为 true、线程被中断、到时间了，都是请对方停下，再等它说停在哪。
     * 换了连接只会问「那一步怎么样了」，绝不换个编号重做。任何时候被打断都不会不说一声就走。
     */
    fun call(id: String, tool: String, args: JsonObject, limitMs: Long, stopped: () -> Boolean): Answer {
        // 中断记在 cut 里，免得它打断后面的等待；走之前还给调用方
        var cut = false
        try {
            if (try { stopped() } catch (_: Exception) { true }) return Answer(StepLedger.State.CANCELLED.name, "已停止，未发送给对方手机。")
            var l = try { line(id) } catch (_: InterruptedException) { cut = true; return Answer(StepLedger.State.CANCELLED.name, "已停止，未发送给对方手机。") }
            // 连上之后、发出之前再看一眼：发出去以后才发现要停，对方可能已经做完了
            if (Thread.interrupted()) cut = true
            if (cut || try { stopped() } catch (_: Exception) { true }) return Answer(StepLedger.State.CANCELLED.name, "已停止，未发送给对方手机。")
            val seq = counter(id).next()
            fun lost(why: String) = Answer(LOST, why, seq = seq)
            val end = System.nanoTime() + limitMs * 1_000_000; var asked = 0L; var lostAt = 0L
            if (!l.channel.say(LinkWire.message("call") { put("seq", seq); put("tool", tool); put("args", args) })) { /* 可能已经发出去一半：当作不知道，往下走查询 */ }
            while (true) {
                synchronized(l.bell) {
                    l.answers.remove(seq)?.let { return it }
                    if (l.over == null) try { l.bell.wait(200) } catch (_: InterruptedException) { cut = true }
                    l.answers.remove(seq)?.let { return it }
                }
                val t = System.nanoTime()
                if (Thread.interrupted()) cut = true
                val halt = cut || try { stopped() } catch (_: Exception) { true }
                if (asked == 0L && (halt || t > end)) { asked = t; l.channel.say("stop") { put("seq", seq) } }
                if (asked != 0L && t - asked > STOP_NS) return lost("已向对方手机发送停止请求，但未收到确认。请在对方手机上查看。")
                if (l.usable) { lostAt = 0; continue }
                if (lostAt == 0L) lostAt = t
                if (t - lostAt > RECONNECT_NS) return lost("与对方手机的连接已断开，无法确定本步骤是否完成。请在对方手机上查看，不要直接重做。")
                l = try { Thread.sleep(1_000); line(id) } catch (_: InterruptedException) { cut = true; continue }
                    catch (_: Offline) { if (registry.all().none { it.id == id }) return lost("配对已解除，不知道这一步有没有做完。"); continue }
                l.channel.say(if (asked != 0L) LinkWire.message("stop") { put("seq", seq) } else LinkWire.message("status") { put("seq", seq) })
            }
        } finally { if (cut) Thread.currentThread().interrupt() }
    }

    // ---- 配对 ----

    enum class PairProgress(val label: String, val timeout: String) {
        OPEN("正在连接配对中转站", "无法连接配对中转站，请检查当前网络"),
        WAIT("已连上中转站，等待另一台手机回应", "中转站已连接，但对方手机未响应。请保持对方的配对页打开，并更换配对码"),
        HANDSHAKE("收到对方回应，正在建立加密连接", "已收到对方回应，但加密连接超时，请两端更新后换新码"),
        VERIFY("已建立加密连接，等待核对码", "加密连接已建立，但未收到核对信息，请换新码重试")
    }
    enum class Phase { DIALING, CHECK, WAITING, DONE, FAILED }
    /** 一次配对。界面隔一会儿看一眼这里的字段。 */
    inner class Joining(private val alias: String, private val myPin: ByteArray, private val random: (Int) -> ByteArray, private val now: () -> Long, private val save: (LinkRegistry.Row, String) -> Unit) {
        @Volatile var phase = Phase.DIALING; private set
        @Volatile var problem = ""; private set
        @Volatile var check = ""; private set
        @Volatile var who = ""; private set
        private var side: LinkPairing.Controller? = null; private var pin = ""; private var channel: LinkChannel? = null; private var wire: Wire? = null
        private val began = now()
        @Volatile var progress = PairProgress.OPEN; private set
        @Volatile private var lastProgress = began
        @Synchronized private fun advance(next: PairProgress) {
            if (phase == Phase.DIALING && next.ordinal > progress.ordinal) {
                lastProgress = now()
                progress = next
            }
        }
        fun secondsLeft() = ((minOf(lastProgress + 20_000, began + 45_000) - now() + 999) / 1000).coerceIn(0,20)
        private fun raw(s: String?) = java.util.Base64.getUrlDecoder().decode(s)

        /** 阻塞到连上为止。 */
        fun dial(code: String) {
            try {
                if (phase != Phase.DIALING) return
                val ch = LinkChannel(pipe(alias, true) { true }, true) { b -> wire!!.send(b) }; channel = ch
                ch.ready = { p -> advance(PairProgress.VERIFY); pin = LinkCode.encode(p); val s = LinkPairing.Controller(myPin, p, random, now); side = s
                    ch.say("pair1") { put("name", name().take(80)); put("model", model.take(80)); put("commit", LinkCode.encode(s.commit()!!)) } }
                ch.got = { m -> step(ch, m) }
                ch.gone = { w -> end(w.ifEmpty { LinkPairing.End.DISCONNECTED.text }) }
                val early = ArrayList<ByteArray>(); var set = false
                val opened = dialer.dial("/link-pair/" + LinkCode.slot(code), null, { b -> advance(PairProgress.HANDSHAKE); val go = synchronized(early) { if (!set) { early.add(b); false } else true }; if (go) ch.receive(b) }, { w -> ch.close(w) })
                wire = opened
                if (phase != Phase.DIALING) { opened.close(); return }
                advance(PairProgress.WAIT)
                ch.start(); synchronized(early) { early.forEach(ch::receive); set = true }
            } catch (e: Offline) { end(e.message.orEmpty()) } catch (e: Exception) { end("连接失败：" + (e.message ?: e.javaClass.simpleName).take(100)) }
        }
        @Synchronized private fun step(ch: LinkChannel, m: LinkWire.Message) {
            if (phase == Phase.FAILED || phase == Phase.DONE) return
            val s = side ?: return ch.close("顺序不对")
            when (m.type) {
                "pair2" -> { who = LinkHost.clean(m.text("name")).ifEmpty { "另一台手机" }; val n = s.reveal(raw(m.text("n"))) ?: return ch.close(s.end!!.text); check = s.check!!
                    if (ch.say("pair3") { put("n", LinkCode.encode(n)) }) phase = Phase.CHECK }
                "linked" -> { if (!s.linked()) return ch.close(s.end?.text ?: "顺序不对")
                    try { val link = m.text("link")!!; val device = m.text("device")!!
                        registry.all().filter { it.pin == pin }.forEach { registry.remove(it.id); drop(it.id) }
                        save(registry.commit(link, pin, who, mapOf("alias" to alias, "device" to device)), m.text("tag")!!); phase = Phase.DONE
                    } catch (_: Exception) { return ch.close(LinkPairing.End.STORAGE.text) }
                    ch.close() }
                else -> ch.close("不该出现的消息")
            }
        }
        /** 本人核对过两边的数字一致。 */
        fun confirm(reverse: String? = null): Boolean { if (reverse != null && LinkCode.normal(reverse) != reverse) return false; val ch = channel ?: return false; if (phase != Phase.CHECK || side?.confirm() != true) { end(side?.end?.text ?: "已取消"); return false }; phase = Phase.WAITING; return ch.say("confirm") { if (reverse != null) put("reverse", reverse) } }
        fun end(why: String) { synchronized(this) { if (phase == Phase.DONE || phase == Phase.FAILED) return; problem = why; phase = Phase.FAILED }; try { channel?.close(); wire?.close() } catch (_: Exception) { } }
        fun tick() {
            val why = synchronized(this) {
                when {
                    phase == Phase.FAILED || phase == Phase.DONE -> return
                    now() - began > LinkPairing.LIMIT_MS + 15_000 -> LinkPairing.End.EXPIRED.text
                    phase == Phase.DIALING && secondsLeft() == 0L -> progress.timeout
                    else -> return
                }.also { problem = it; phase = Phase.FAILED }
            }
            // Never wait on WebSocket or channel locks from Compose.
            Thread { runCatching { wire?.close() }; runCatching { channel?.close(why) } }.start()
        }
    }
    companion object {
        const val LOST = "LOST"
        private const val RECONNECT_NS = 60_000_000_000L
        private const val STOP_NS = 8_000_000_000L
    }
}
