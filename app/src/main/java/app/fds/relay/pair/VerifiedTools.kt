package app.fds.relay.pair

import android.content.Context
import app.fds.core.execution.RequestCoordinator
import app.fds.core.execution.RequestCoordinator.RequestContext
import app.fds.core.tool.ToolResult
import app.fds.update.SensitiveConfirm
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.json.*
import org.json.JSONObject

/** Narrow, opt-in bridge for the first end-to-end admission test. No inherited grants. */
internal class VerifiedTools(
    private val coordinator: RequestCoordinator,
    private val confirm: (String) -> Boolean,
    private val now: () -> Long = { android.os.SystemClock.elapsedRealtime() }
) {
    fun dispatch(lease: PairingCore.Lease, resource: String, gen: Int, id: String,
                 tool: String, input: JSONObject, respond: (app.fds.relay.RelayReply) -> Unit) {
        fun denied() = respond(app.fds.relay.RelayReply(false, "这次请求未获授权或已失效"))
        // 已配对的连接：整套工具走与老连接相同的审批路径（铁律、白名单、以后都允许），身份 = 这个通行证
        PairedTools.host?.let { h ->
            if (!lease.live()) return denied()
            val args = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(input.toString()) as JsonObject }
                .getOrNull() ?: return denied()
            return h(lease, tool, args) { r -> if (!lease.deliver { respond(r) }) denied() }
        }
        val start = now()
        val active = coordinator.cancellationCheck()
        fun current() = active() && !Thread.currentThread().isInterrupted &&
            now() - start in 0L until 90_000L && lease.live()
        if (!current() || tool != "fds_call" || input.length() != 2 ||
            input.opt("tool") != "calc.eval") return denied()
        val args = input.optJSONObject("args") ?: return denied()
        val expr = args.opt("expr") as? String ?: return denied()
        if (args.length() != 1 || expr.isBlank() || !EXPR.matches(expr)) return denied()
        // Never consult the mutable wire object after the confirmation has been built.
        val payload = buildJsonObject { put("expr", expr) }
        val ctx = RequestContext(lease.connectionId, lease.clientId, resource, gen.toLong(),
            id, "calc.eval", digest(payload))
        val body = "仅本次计算并向该连接返回数字结果。\n连接 " + lease.connectionId.take(12) +
            "（对方自称「" + lease.name + "」）\n服务 " + java.net.URI(resource).rawAuthority +
            "\n工具 calc.eval\n算式 " + expr
        if (!confirm(body) || !current()) return denied()
        val result = coordinator.submitExternal(ctx, payload) {
            current() && RequestCoordinator.externalContext().let { it == null || it === ctx }
        }
        val output = (result as? ToolResult.Success)?.data?.get("result") as? JsonPrimitive
        val text = output?.content
        if (text == null || !NUMBER.matches(text) || !current()) return denied()
        if (!lease.deliver { respond(app.fds.relay.RelayReply(true, text)) }) denied()
    }

    companion object {
        private val EXPR = Regex("[0-9 .()+*/%^sqrt-]{1,200}")
        private val NUMBER = Regex("-?[0-9]{1,64}([.,][0-9]{1,16})?")
        internal fun digest(payload: JsonObject): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(payload.toString().toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }

        fun onPhone(context: Context, coordinator: RequestCoordinator) =
            VerifiedTools(coordinator, { body ->
                val answer = AtomicReference<Boolean?>(null)
                val ready = CountDownLatch(1)
                fun signal(ok: Boolean) { if (answer.compareAndSet(null, ok)) ready.countDown() }
                SensitiveConfirm.request(context.applicationContext, "允许外部 AI 使用计算器", body,
                    { signal(true); "本人已确认" }, { signal(false) })
                try { ready.await(80, TimeUnit.SECONDS) && answer.get() == true }
                finally { signal(false) }
            })
    }
}
