package app.fds.relay

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import app.fds.Button
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 外部 AI 配对界面（Claude 负责界面）。配对码签发、校验、撤销都由安全主管的内核实现 [ExternalPairing]；
 * 内核没接上时用 [ExternalPairing.Off]，界面只显示「还没启用」。
 * 批准必须在内核里过生物识别（本界面只发起，不自己判定）。
 */
interface ExternalPairing {
    data class Conn(val id: String, val name: String, val createdAt: Long, val lastUsed: Long)
    /** 待你确认的连接请求。name 是对方自称，redirectHost 是确认后跳回的网站。 */
    data class Pending(val id: String, val name: String, val redirectHost: String, val scope: String)

    val enabled: Boolean
    fun newCode(): Pair<String, Long>?
    fun cancelCode()
    fun codeActive(value: String): Boolean = enabled
    fun connections(): List<Conn>
    fun pending(): List<Pending>
    /** 发起批准：内核自己弹生物识别，结果回调（人话）。 */
    fun approve(context: android.content.Context, pendingId: String, onResult: (String) -> Unit)
    fun deny(pendingId: String)
    fun revoke(id: String)
    fun revokeAll()

    object Off : ExternalPairing {
        override val enabled = false
        override fun newCode() = null
        override fun cancelCode() {}
        override fun connections() = emptyList<Conn>()
        override fun pending() = emptyList<Pending>()
        override fun approve(context: android.content.Context, pendingId: String, onResult: (String) -> Unit) = onResult("还没启用")
        override fun deny(pendingId: String) {}
        override fun revoke(id: String) {}
        override fun revokeAll() {}
    }

    companion object {
        /** 安全主管接线时把真实现放进来。 */
        @Volatile var current: ExternalPairing = Off

        /** 配对码显示成 4+4，好念好输。 */
        /** 原样显示 8 位，不加空格（用户会连空格一起输）。 */
        fun pretty(code: String) = code
    }
}

/** 配对界面的状态（不依赖 Compose，可单测）。每次动作后立刻重新从内核读，不靠界面自己记。 */
class PairingModel(private val p: ExternalPairing, private val clock: () -> Long = System::currentTimeMillis) {
    var code: Pair<String, Long>? = null; private set
    var conns: List<ExternalPairing.Conn> = emptyList(); private set
    var pending: List<ExternalPairing.Pending> = emptyList(); private set
    var msg = ""; private set
    var version = 0; private set

    /** 还没过期的配对码；过期就清掉。 */
    fun liveCode(): Pair<String, Long>? { val c = code ?: return null; if (c.second <= clock() || !p.codeActive(c.first)) { code = null; return null }; return c }
    fun secondsLeft() = liveCode()?.let { ((it.second - clock()) / 1000).coerceAtLeast(0) } ?: 0

    fun refresh() {
        conns = try { p.connections() } catch (e: Exception) { emptyList() }
        pending = try { p.pending() } catch (e: Exception) { emptyList() }
        liveCode(); version++
    }
    fun generate() { code = p.newCode()?.takeIf { it.second > clock() }; if (code == null) msg = "没生成成功，稍后再试"; refresh() }
    fun cancel() { p.cancelCode(); code = null; refresh() }
    fun deny(id: String) { p.deny(id); refresh() }
    fun revoke(c: ExternalPairing.Conn) {
        msg = try { p.revoke(c.id); "已撤销：" + c.name + " #" + c.id.take(4) }
        catch (_: Exception) { "撤销未能确认，请保持连接关闭并核对配对记录" }
        refresh()
    }
    fun revokeAll() {
        msg = try { p.revokeAll(); "已全部撤销" }
        catch (_: Exception) { "撤销未能确认，请保持连接关闭并核对配对记录" }
        refresh()
    }
    /** 请求已经过期/被处理就不再发起验证。返回是否真的发起了。 */
    fun approve(id: String, start: ((String) -> Unit) -> Unit): Boolean {
        refresh()
        if (pending.none { it.id == id }) { msg = "这个请求已经过期，让对方重新发起"; version++; return false }
        start { r -> msg = r; refresh() }
        return true
    }
}

@Composable
fun ExternalPairingCard(p: ExternalPairing = ExternalPairing.current) {
    val c = LocalContext.current
    val m = remember(p) { PairingModel(p) }
    var ver by remember { mutableStateOf(0) }
    var askAll by remember { mutableStateOf(false) }
    val main = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    fun bump() { ver = m.version }
    LaunchedEffect(p) { var n = 0; while (true) { if (n++ % 3 == 0) m.refresh() else m.liveCode(); ver = m.version + n; delay(1000) } }
    val df = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    if (ver < 0) return // 读一下 ver，状态变了就重绘

    Text("配对新的外部 AI", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
    if (!p.enabled) {
        Text("新的配对方式还在做安全验收，暂时没启用。现在还是用上面的地址连接。", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Text("1. 在 ChatGPT / Claude 里添加 FDS 连接器；2. 它会打开一个网页要配对码；3. 在这里点「生成配对码」，把码填进网页；4. 回到这里确认。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val cur = m.liveCode()
    if (cur == null) {
        Button(onClick = { m.generate(); bump() }) { Text("生成配对码") }
    } else {
        Text(ExternalPairing.pretty(cur.first), fontFamily = FontFamily.Monospace, fontSize = 34.sp, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("" + m.secondsLeft() + " 秒后失效，只能用一次", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { m.cancel(); bump() }) { Text("作废") }
        }
        Text("只在 FDS 自己的配对网页里输入，不要告诉任何人或 AI。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
    for (x in m.pending) Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.padding(12.dp)) {
            Text("有 AI 请求连接你的手机", fontWeight = FontWeight.Bold)
            Text("对方自称：" + x.name.ifBlank { "（未填）" } + "（自称的名字不一定可信）", style = MaterialTheme.typography.bodySmall)
            Text("确认后跳回：" + x.redirectHost, style = MaterialTheme.typography.bodySmall)
            Text("配对只证明身份；它每次动手机仍然按权限问你。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row {
                Button(onClick = { m.approve(x.id) { done -> p.approve(c, x.id) { r -> main.post { done(r); bump() } } }; bump() }) { Text("验证并允许") }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = { m.deny(x.id); bump() }) { Text("拒绝") }
            }
        }
    }
    Text("已配对的外部 AI", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
    if (m.conns.isEmpty()) Text("还没有。", style = MaterialTheme.typography.bodySmall)
    val confirm = app.fds.rememberConfirm()
    for (x in m.conns) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(Modifier.weight(1f)) {
            Text(x.name + " #" + x.id.take(4))
            Text("配对于 " + df.format(Date(x.createdAt)) + " · 最近使用 " + df.format(Date(x.lastUsed)), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = { confirm.ask("撤销「${x.name}」的配对？", "它会立刻断开，权限一起收回。以后要用得重新配对。") { m.revoke(x); bump() } }) { Text("撤销", color = MaterialTheme.colorScheme.error) }
    }
    if (m.conns.size > 1) TextButton(onClick = { askAll = true }) { Text("全部撤销", color = MaterialTheme.colorScheme.error) }
    if (m.msg.isNotEmpty()) Text(m.msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    if (askAll) AlertDialog(onDismissRequest = { askAll = false }, title = { Text("撤销全部外部 AI？") },
        text = { Text("它们会立刻断开，要再用得重新配对。") },
        confirmButton = { TextButton(onClick = { m.revokeAll(); askAll = false; bump() }) { Text("撤销", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { askAll = false }) { Text("取消") } })
}
