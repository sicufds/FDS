package app.fds

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.core.isolation.EmbeddedShellStartup.Phase
import app.fds.core.isolation.EmbeddedShellStartup.Snapshot
import kotlinx.coroutines.delay

/** 「高级权限」页里的一段，默认收起。底层传输接通前只能做前三步的准备。 */
@Composable
internal fun BridgeGuideSection(openDeveloperOptions: () -> String) {
    val c = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var wifi by remember { mutableStateOf(onWifi(c)) }
    // 真实状态；读不到时为 null，不拿默认值冒充
    var snapshot by remember { mutableStateOf<Snapshot?>(null) }
    val wired = BridgeControls.wired
    fun refresh() = BridgeControls.snapshot { snapshot = it }
    LaunchedEffect(open) { while (open) { wifi = onWifi(c); refresh(); delay(1500) } }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("FDS 内置启动器（开发中）", style = MaterialTheme.typography.titleSmall)
        Text("目标是不再依赖 Shizuku。目前还不能使用，需要高级权限请先用下面的方式。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { open = !open }) { Text(if (open) "收起步骤" else "查看步骤") }
        if (!open) return@Column
        val now = snapshot
        Text("状态：" + (now?.let { BridgeGuide.status(it) } ?: "正在读取"), style = MaterialTheme.typography.bodySmall)
        for ((n, step) in BridgeGuide.steps(now ?: Snapshot(Phase.IDLE, null, false), wifi, wired).withIndex()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("${n + 1}. ${step.title}", style = MaterialTheme.typography.bodyMedium)
                    Text(step.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(step.mark.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }
        }
        if (!wifi) TextButton(onClick = {
            msg = try { c.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "" }
                catch (_: RuntimeException) { "打开设置失败，请手动检查。" }
        }) { Text("打开 Wi-Fi 设置") }
        TextButton(onClick = { msg = openDeveloperOptions() }) { Text("打开开发者选项") }
        if (now != null && BridgeGuide.canBegin(now, wired)) {
            Text("先将 FDS 与系统设置分屏，再点击开始，然后在系统中打开「使用配对码配对设备」。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // 不用 NEW_TASK：要留在 FDS 所在的那一半屏幕
            TextButton(onClick = {
                msg = try { c.startActivity(Intent(c, BridgePairingActivity::class.java)); "" }
                    catch (_: RuntimeException) { "无法打开配对页面。" }
            }) { Text("开始配对") }
        }
        if (now != null && BridgeGuide.canCancel(now)) TextButton(onClick = {
            BridgeControls.cancel { ok -> msg = if (ok) "已取消本次操作，本机凭据仍保留。" else "取消失败，请重试。"; refresh() }
        }) { Text("取消") }
        TextButton(onClick = {
            app.fds.update.SensitiveConfirm.request(app.fds.update.SensitivePolicy.OPTIONAL, c, "清除本机凭据",
                "将停止当前操作，并删除 FDS 保存在本机的启动器凭据。系统无线调试中的配对记录需要你另行删除。",
                { BridgeControls.forgetBlocking() }, { msg = it; refresh() })
        }) { Text("清除本机凭据") }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall)
    }
}

@Suppress("DEPRECATION")
private fun onWifi(c: Context): Boolean = try {
    val cm = c.getSystemService(ConnectivityManager::class.java)
    cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
} catch (_: RuntimeException) { false }
