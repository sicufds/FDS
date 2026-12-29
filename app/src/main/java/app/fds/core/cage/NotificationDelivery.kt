package app.fds.core.cage

import android.content.Context
import app.fds.CageAccess
import app.fds.Principals
import app.fds.core.ai.*
import app.fds.core.cage.CageNetworkPolicy as Policy
import java.net.HttpURLConnection
import java.net.URI
import kotlinx.serialization.json.*

internal object NotificationDelivery {
    fun host(address: String): String? = try {
        val uri = URI(address)
        val raw = uri.host
        if (!uri.scheme.equals("https", true) || uri.rawUserInfo != null || raw == null ||
            uri.port !in -1..65535 || uri.port == 0 || raw.endsWith("..")) null
        else Cage.provider(raw)?.takeUnless { it == Cage.PAIRED }
    } catch (_: Exception) { null }

    fun effects(id: String, args: JsonObject, to: Recipient, data: JsonObject? = null): Set<Policy.Effect> {
        val effect = ToolEffects.of(id) { (args[it] as? JsonPrimitive)?.contentOrNull.orEmpty() }
            ?: return emptySet()
        val more = carried(id, args)
        return ToolEffects.delivery(id, if (more.isEmpty()) effect else effect.copy(holds = effect.holds + more), to, data == null || when {
            id == "remote.run" -> Holds.NOTIFICATION in RemoteMarks.read(data)
            else -> NotificationFrame.visible(data)
        })
    }

    /** 会把一张图的内容交给智能体的工具。图来自另一台手机时，当时的标记跟着它走。 */
    private val looks = setOf("image.view", "vision.look", "vision.detect", "doc.read", "file.inspect")
    private fun carried(id: String, args: JsonObject): Set<Holds> =
        if (id !in looks) emptySet() else app.fds.TaskOutputs.ctx?.let { RemotePictures.named(it, args) }?.holds?.intersect(RemoteMarks.PRIVATE).orEmpty()

    private val people = setOf("contacts.find", "calendar.query", "clipboard.read")
    /** 只有个人信息、没有通知。两样都有时按通知处理，更严。 */
    private fun personal(id: String, args: JsonObject, data: JsonObject?): Boolean = id in people ||
        (if (id == "remote.run") data?.let { RemoteMarks.read(it) }.orEmpty() else carried(id, args)).let { Holds.PERSONAL in it && Holds.NOTIFICATION !in it }

    /** 被控端：这一步交出去的结果里可能有什么。 */
    fun marks(id: String, args: JsonObject, data: JsonObject?, ok: Boolean): Set<Holds> =
        RemoteMarks.of(id, ToolEffects.of(id) { (args[it] as? JsonPrimitive)?.contentOrNull.orEmpty() }, data == null || NotificationFrame.visible(data), ok) + if (ok) carried(id, args) else emptySet()

    // Until a sink can prove its own recipient, it cannot consume notification-derived arguments.
    private val localReads = setOf("calc.eval", "methods", "fds.status", "screen.read", "screen.read_image",
        "screen.elements", "screen.capture", "image.view", "screen.wait_for", "screen.wait_text", "notifications.read", "fds.task_result")
    /** 参数只用来指定应用、方向或给用户看的话，带不走内容。 */
    private val navigation = setOf("screen.back", "screen.scroll", "screen.nav", "device.open_app", "device.list_apps",
        "app.find", "user.ask", "user.help", "perm.request", "trust.request", "display.own", "plugin.list", "plugin.result", "plugin.stop")
    private val touches = setOf("screen.tap", "screen.tap_point", "screen.long_press", "screen.swipe", "screen.hold")

    enum class After { DIRECT, ASK, DENY }

    /**
     * 读到通知内容之后，这一步还能不能做。
     * DIRECT：带不走内容。ASK：可能把内容写下来或送出去，由用户看过完整参数后逐次决定，不接受已记住的授权。
     * DENY：未知工具、禁用工具、以某个账号对外发送的工具。
     * keyboard：输入法打开时，点屏幕等于打字。
     */
    fun after(id: String, args: JsonObject, keyboard: Boolean): After {
        if (id in localReads || id in navigation) return After.DIRECT
        if (id in touches) return if (keyboard) After.ASK else After.DIRECT
        val e = ToolEffects.of(id) { (args[it] as? JsonPrimitive)?.contentOrNull.orEmpty() } ?: return After.DENY
        if (Cls.FORBIDDEN in e.classes || Policy.Effect.USE_ACCOUNT in e.network ||
            Policy.Effect.SEND_NOTIFICATION in e.network) return After.DENY
        // 要离开手机或交给别处的内容必须能让用户看全；只写进自己工作区的可以更长，之后要送出去时还会再问
        val stays = e.network.isEmpty() && !e.delegates && e.classes.all { it == Cls.A || it == Cls.D1 }
        return if (!stays && args.toString().length > CARRY_MAX) After.DENY else After.ASK
    }

    /** 点屏幕是否等于打字：输入法开着、应用自带的键盘（取款、验证码那种数字盘），或页面读不出内容。 */
    fun keyboardOpen(): Boolean = try {
        val windows = app.fds.tools.screen.FdsAccessibilityService.instance?.windows.orEmpty()
        if (windows.any { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }) true else {
            val labels = ArrayList<String>(); var left = 1500
            fun visit(n: android.view.accessibility.AccessibilityNodeInfo?) {
                if (n == null || --left < 0) return
                (n.text ?: n.contentDescription)?.toString()?.trim()?.takeIf { it.isNotEmpty() && n.isVisibleToUser }?.let { labels.add(it) }
                for (i in 0 until n.childCount) visit(n.getChild(i))
            }
            windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }.forEach { visit(it.root) }
            left < 0 || looksLikeKeys(labels)
        }
    } catch (_: Exception) { true }

    /** 八个以上不同的单个字母或数字，按自带键盘处理；几乎没有文字的页面判断不了，也按键盘处理。 */
    internal fun looksLikeKeys(labels: List<String>): Boolean = labels.size < 3 ||
        labels.filter { it.length == 1 && (it[0] in '0'..'9' || it[0].lowercaseChar() in 'a'..'z') }.map { it.lowercase() }.distinct().size >= 8

    /** 给用户看的确认内容：必须能看到实际参数，藏不下的部分要说明。 */
    fun carryText(what: String, args: JsonObject): String {
        // 看不见的字符写成 \\uXXXX，让用户看得到
        val all = args.toString().map { if (it.isISOControl() || it.category == CharCategory.FORMAT) "\\u%04X".format(it.code) else it.toString() }.joinToString("")
        return "AI 已读取通知或个人信息，本步骤可能保存或发送这些内容。请确认下方不包含您不希望外传的信息。\n\n" + what.take(100) + "\n" + all.take(CARRY_MAX) +
            if (all.length > CARRY_MAX) "\n…后面还有 ${all.length - CARRY_MAX} 字没有显示，不确定请拒绝。" else ""
    }
    private const val CARRY_MAX = 4000
    /** 确认弹窗里的勾选项。 */
    fun releaseLabel(where: String) = "${where}内不再为此询问（它读到的通知和个人信息可能被带出去）"

    class Guard(private val context: Context?, private val subject: String, private val to: Recipient,
                private val address: String?, private val live: () -> Boolean) {
        private fun snapshot(url: String?): Policy.Snapshot {
            val provider = when (to) {
                Recipient.EXTERNAL_AGENT -> Cage.PAIRED.takeIf { app.fds.Principals.remote(subject) }
                Recipient.OWN_CLOUD_MODEL -> url?.let { host(it) }?.takeIf { subject.startsWith("local:") }
                else -> null
            }
            if (context == null || !live() || (provider == null && to != Recipient.THIRD_PARTY))
                return Cage.closed(subject)
            return CageAccess.snapshot(context, subject, provider = provider)
        }

        private var bound: Policy.Snapshot? = null
        @Volatile var sensitive = false
            private set
        /** 用户在弹窗里选了不再询问。只影响询问，不影响「不写入聊天记录」；再次读到新内容会重新询问。 */
        @Volatile var released = false
            private set
        fun release() { released = true }
        private fun recordDelivery() {
            sensitive = true
            released = false
            delivered.incrementAndGet()
        }
        fun before(id: String, args: JsonObject): Policy.Snapshot? =
            if (!personal(id, args, null) && effects(id, args, to).isEmpty()) null else snapshot(address)

        fun filter(id: String, args: JsonObject, data: JsonObject, before: Policy.Snapshot?): JsonObject {
            if (personal(id, args, data)) {
                recordDelivery()
                if (to != Recipient.ON_DEVICE) {
                    val now = snapshot(address)
                    if (before != now || now.blocked || !now.network || now.effectiveLevel == Policy.Level.CHAT ||
                        (bound != null && bound != now)) return ToolEffects.withheld(id, data)
                    bound = now
                }
                return data
            }
            val effects = effects(id, args, to, data)
            if (effects.isEmpty()) {
                // 本机模型读到通知不算外发，但它的结果之后可能被取走
                if (effects(id, args, Recipient.THIRD_PARTY, data).isNotEmpty()) {
                    val local = context?.let { CageAccess.snapshot(it, subject) }
                    if (!live() || local == null || Policy.check(local, setOf(Policy.Effect.READ_NOTIFICATION)) != Policy.Decision.PASS_TO_CORE)
                        return ToolEffects.withheld(id, data)
                    recordDelivery()
                }
                return data
            }
            val now = snapshot(address)
            if (before != now || (bound != null && bound != now) ||
                Policy.check(now, effects) != Policy.Decision.PASS_TO_CORE)
                return ToolEffects.withheld(id, data).let {
                    if (id == "screen.read_image" || id == "screen.elements") JsonObject(it + ("why" to JsonPrimitive("未能排除画面包含通知"))) else it
                }
            bound = now
            recordDelivery()
            return data
        }

        fun <T> sending(block: () -> T): T {
            val original = bound ?: return block()
            val old = active.get()
            active.set { url -> original == snapshot(url) && url == address }
            try {
                verify(address)
                return block()
            } finally { if (old == null) active.remove() else active.set(old) }
        }
    }

    fun local(pin: Principals.LocalPin?, backend: ChatBackend): Guard {
        val endpoint = when (backend) {
            is DeepSeekBackend -> backend.endpoint
            is AnthropicBackend -> backend.endpoint
            else -> null
        }
        val to = when {
            endpoint != null -> Recipient.OWN_CLOUD_MODEL
            backend is app.fds.local.LocalBackend -> Recipient.ON_DEVICE
            else -> Recipient.THIRD_PARTY
        }
        return Guard(app.fds.TaskOutputs.ctx, pin?.let { Principals.localId(it.roleId) }.orEmpty(),
            to, endpoint) { pin?.live() == true }
    }

    /** 通知内容真正交给过智能体的次数。前后不变，说明这段时间的任务没用到通知内容。 */
    internal val delivered = java.util.concurrent.atomic.AtomicLong()
    private val active = ThreadLocal<(String?) -> Boolean>()
    private fun verify(url: String?) {
        if (active.get()?.invoke(url) == false) throw java.io.IOException("通知交付授权已变化，已停止发送")
    }
    fun beforeWrite(conn: HttpURLConnection) {
        if (active.get() == null) return
        conn.instanceFollowRedirects = false
        verify(conn.url.toExternalForm())
    }
}
