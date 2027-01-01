package app.fds.qqarchive

import org.json.JSONObject
import java.net.URI
import java.util.UUID

/** No remote hosts, URL credentials, redirects or QQ passwords. Access is for one conversation. */
internal class PersonalBinding(val account: String, val peer: String, val group: Boolean,
                               val url: String, val history: Boolean, val send: Boolean) {
    companion object {
        fun id(s: String) = s.matches(Regex("[1-9][0-9]{0,17}"))
        fun endpoint(url: String): Boolean = runCatching {
            val u = URI(url)
            url.length <= 160 && u.scheme in setOf("ws","wss") && u.host == "127.0.0.1" &&
                u.port in 1024..65535 && u.rawAuthority == "127.0.0.1:${u.port}" &&
                u.rawPath.matches(Regex("[a-zA-Z0-9/_-]*")) && u.rawQuery == null && u.rawFragment == null
        }.getOrDefault(false)
        fun token(s: String) = s.length in 12..256 && s.all { it.code in 33..126 }
    }
    init { require(id(account) && id(peer) && (group || account != peer) && endpoint(url)) }
    val room = PersonalChannel.Chat(if (group) PersonalChannel.Kind.GROUP else PersonalChannel.Kind.DIRECT,
        peer, if (group) "群聊 $peer" else "私聊 $peer")
    val title get() = "本人 $account · ${room.name}"
}

internal data class InboxState(val phase: String = "未连接", val ready: Boolean = false,
    val busy: Boolean = false, val older: Boolean = false, val added: Int = 0, val mine: Int = 0,
    val skipped: Int = 0, val history: String = "", val delivery: String = "")

/** Single worker. Correlation IDs are unique per request. Never replay sends or import a page across a login change. */
internal class PersonalSession(
    private val binding: PersonalBinding,
    private val transport: (String) -> Boolean,
    private val write: (List<PersonalChannel.Event>,Boolean) -> PersonalChannel.Report,
    private val submit: (UUID,String,Runnable) -> PersonalChannel.Result,
    private val clock: () -> Long,
    private val publish: (InboxState) -> Unit
) {
    private enum class Op { LOGIN, VERIFY, BEFORE_HISTORY, HISTORY, AFTER_HISTORY, BEFORE_SEND, SEND }
    private var op: Op? = null
    private var echo = ""
    private var deadline = 0L
    private var verifiedAt = 0L
    private var closed = false
    private var state = InboxState(phase="正在核对本人账号")
    private var pendingPage: PersonalWire.Batch? = null
    private var draft: Pair<UUID,String>? = null
    private var anchor: String? = null
    private val anchors = hashSetOf<String>()
    private val consumed = hashSetOf<UUID>()
    private fun report(s: InboxState = state) {
        state = s.copy(busy=op!=null)
        publish(state)
    }
    private fun ask(operation: Op, action: String = "get_login_info", params: JSONObject = JSONObject()) {
        check(!closed && op == null)
        op = operation
        echo = UUID.randomUUID().toString()
        deadline = clock() + 18000
        val packet = JSONObject().put("action",action).put("params",params).put("echo",echo)
        check(transport(packet.toString()))
        report()
    }
    fun open() = ask(Op.LOGIN)
    fun tick() {
        if (closed) return
        if (op != null && clock() >= deadline) error("服务响应超时")
        if (op == null && state.ready && clock() - verifiedAt >= 60000) ask(Op.VERIFY)
    }
    fun more() {
        if (!binding.history || !state.older || !state.ready || closed || op!=null) return
        ask(Op.BEFORE_HISTORY)
    }
    fun approved(id: UUID, text: String) {
        if (closed || !binding.send || !state.ready || op!=null || !Outgoing.safe(text) ||
            consumed.size >= 256 || !consumed.add(id)) {
            if (!closed && op != Op.SEND && op != Op.BEFORE_SEND)
                report(state.copy(delivery="本次未提交，请检查连接和授权"))
            return
        }
        draft = id to text
        state = state.copy(delivery="正在核对发送账号")
        ask(Op.BEFORE_SEND)
    }
    fun close(reason: String): InboxState {
        if (closed) return state
        closed = true
        val delivery = when(op) {
            Op.SEND -> "发送结果未知，请先在 QQ 核对。不会重发"
            Op.BEFORE_SEND -> "未能核实账号，未发送"
            else -> state.delivery
        }
        op = null
        draft = null
        pendingPage = null
        report(state.copy(ready=false,older=false,phase=reason,delivery=delivery))
        return state
    }
    private fun save(rows: List<PersonalChannel.Event>, history: Boolean) {
        if (rows.isEmpty()) return
        val r = write(rows,history)
        state = state.copy(added=state.added+r.added,mine=state.mine+r.own,
            skipped=state.skipped+r.filtered+r.muted+r.duplicate)
    }
    private fun sendText() {
        val (id,text) = requireNotNull(draft)
        draft = null
        val params = PersonalWire.textParams(binding.room,text)
        var offered = false
        val result = submit(id,text,Runnable {
            state = state.copy(delivery="已请求发送，等待服务回执")
            ask(Op.SEND,if (binding.group) "send_group_msg" else "send_private_msg",params)
            offered = true
        })
        if (!offered) {
            if (op == Op.SEND) error("发送结果未知")
            report(state.copy(delivery=if (result==PersonalChannel.Result.ALREADY_CLAIMED)
                "该次发送确认已使用，未重复提交" else "发送未确认，请核对"))
        }
    }
    private fun history() {
        state = state.copy(history="正在读取历史记录")
        ask(Op.HISTORY,"get_history_msg",PersonalWire.historyParams(binding.room,anchor))
    }
    private fun commitPage() {
        val batch = requireNotNull(pendingPage)
        pendingPage = null
        save(batch.rows,true)
        val next = batch.older
        val more = next!=null && anchors.size < 512 && anchors.add(next)
        if (more) anchor = next
        report(state.copy(skipped=state.skipped+batch.skipped, older=more,history=when {
            batch.rows.isEmpty() -> "本页无可核实的新记录"
            !more -> "历史游标已停止，未继续请求"
            else -> "已核对本页 ${batch.rows.size} 条历史消息"
        }))
    }
    fun receive(frame: String) {
        if (closed) return
        if (op != null && clock() >= deadline) error("服务响应超时")
        require(frame.length <= 1024*1024)
        val o = JSONObject(frame)
        val id = binding.account
        if (o.has("self_id")) require(o.opt("self_id").toString() == id)
        if (o.has("post_type")) {
            if (!state.ready) return
            val row = PersonalWire.event(o,id,binding.room,false) ?: return
            save(listOf(row),false)
            report()
            return
        }
        val step = op ?: return
        if (o.opt("echo") != echo) return
        val data = o.optJSONObject("data")
        if (data?.has("self_id") == true) require(data.opt("self_id").toString() == id)
        val ok = o.opt("status") == "ok" && o.opt("retcode").toString() == "0"
        if (step == Op.SEND) {
            val mid = data?.opt("message_id")?.toString()?.toLongOrNull()
            op = null
            report(state.copy(delivery=when {
                ok && mid != null && mid != 0L -> "服务已受理，请以 QQ 会话为准"
                o.opt("status") == "failed" -> "服务拒绝本次发送，未重试"
                else -> "发送结果未知，请先在 QQ 核对。不会重发"
            }))
            return
        }
        if (step == Op.HISTORY && (!ok || data == null)) {
            op = null
            report(state.copy(history="服务未提供此会话的历史记录",older=false))
            return
        }
        check(ok && data != null)
        if (step == Op.HISTORY) {
            pendingPage = PersonalWire.page(data,id,binding.room,anchor)
            op = null
            ask(Op.AFTER_HISTORY)
            return
        }
        check(data.opt("user_id").toString()==id)
        verifiedAt = clock()
        op = null
        when(step) {
            Op.LOGIN -> {
                state = state.copy(ready=true,phase="已核对账号 · 等待指定会话的消息")
                if (binding.history) history() else report()
            }
            Op.BEFORE_HISTORY -> history()
            Op.AFTER_HISTORY -> commitPage()
            Op.BEFORE_SEND -> sendText()
            else -> report()
        }
    }
}
