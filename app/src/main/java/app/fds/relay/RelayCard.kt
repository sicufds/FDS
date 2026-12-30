package app.fds.relay

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import app.fds.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.relay.pair.PairingHost
import kotlinx.coroutines.delay

/** 给状态入口的一句话：只显示可理解的连接状态，不泄露当前请求细节。 */
fun relaySummary(c: Context): String {
    // 1.9.267：只剩配对登录，状态看配对连接
    if (!app.fds.relay.pair.PairingHost.on(c)) return "未启用"
    val n = try { app.fds.relay.ExternalPairing.current.connections().size } catch (e: Exception) { 0 }
    val s = app.fds.relay.pair.PairingHost.state
    return when {
        s.startsWith("已连接") -> if (n > 0) "已连接 · 已配对 $n 个 AI" else "已连接 · 未配对 AI"
        s.startsWith("正在") -> "正在连接"
        s.contains("重连") -> "正在重新连接"
        s.startsWith("启动失败") -> "启动失败，点击查看"
        else -> s
    }
}

@Composable
fun relaySummaryState(c: Context): String {
    var summary by remember(c) { mutableStateOf(relaySummary(c)) }
    LaunchedEffect(c) {
        while (true) {
            summary = relaySummary(c)
            delay(1500)
        }
    }
    return summary
}

/** 外部 AI 连接：只有配对登录一种方式。每个 AI 单独配对、单独管权限、单独撤销。 */
@Composable
fun RelayCard() {
    app.fds.ProtectSelf()
    val c = LocalContext.current
    var on by remember { mutableStateOf(PairingHost.on(c)) }
    var state by remember { mutableStateOf(PairingHost.state) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(on) { while (true) { state = PairingHost.state; delay(1000) } }

    app.fds.FdsCard {
        Text("外部 AI 连接", style = MaterialTheme.typography.titleMedium)
        Text("允许 Claude、ChatGPT 等外部 AI 操作本机。每个 AI 单独配对、独立授权，可随时撤销。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("需先开启无障碍（读屏和点击）和悬浮窗（确认窗口）。", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("配对登录", style = MaterialTheme.typography.bodyLarge)
                Text(if (on) state else "未启用", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = on, onCheckedChange = {
                on = it
                c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().putBoolean(PairingHost.KEY, it).apply()
                PairingHost.sync(c)
            })
        }
        if (on) {
            val address = remember {
                runCatching { "https://" + PairingHost.TEST_HOST + "/mcp-v3/" + DeviceTrustKey.deviceId() }.getOrDefault("")
            }
            if (address.isNotEmpty()) {
                Text("提供给 AI 的连接器地址（可公开，仅凭地址无法执行任何操作）", style = MaterialTheme.typography.bodySmall)
                Text(address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                TextButton(onClick = {
                    (c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(ClipData.newPlainText("FDS", address))
                    copied = true
                }) { Text(if (copied) "已复制" else "复制地址") }
            }
            KeepRow()
            key(state) { ExternalPairingCard() }
        }
    }
}

/** 息屏后还能不能连：系统的省电限制没放开时，手机休眠后会断网。只有用户自己能改。 */
@Composable
internal fun KeepRow() {
    val c = LocalContext.current
    var free by remember { mutableStateOf(LinkKeeper.unlimited(c)) }
    var missing by remember { mutableStateOf(app.fds.KeepSetup.missing(c)) }
    LaunchedEffect(Unit) { while (true) { delay(1500); free = LinkKeeper.unlimited(c); missing = app.fds.KeepSetup.missing(c) } }
    val last = remember { LinkKeeper.last(c) }
    Text(if (free) "息屏后保持连接：已允许" else "息屏一段时间后，系统会断开连接。允许 FDS 后台不受省电限制后可保持连接，耗电略有增加。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    app.fds.KeepSetupButton(if (missing > 0) "一键设置（$missing 项未完成）" else "查看运行设置")
    if (last.isNotEmpty()) Text("$last。如频繁出现，请使用上方的设置，允许 FDS 自启动和后台运行。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
