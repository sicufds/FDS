package app.fds.launcher

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.Button
import app.fds.OutlinedButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** 「高级权限」页最上面的一段：FDS 自带的服务，不用另装 Shizuku。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LauncherSection() {
    val c = LocalContext.current
    var state by remember { mutableStateOf(BuiltInShell.State.OFF) }; var said by remember { mutableStateOf("") }; var problem by remember { mutableStateOf("") }; var usb by remember { mutableStateOf(true) }; var lost by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { while (true) { usb = BuiltInShell.usbDebugging(c); state = withContext(Dispatchers.IO) { BuiltInShell.state() }; problem = BuiltInShell.problem; lost = BuiltInShell.lost(); delay(1000) } }
    fun open(action: String) = try { c.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { said = "无法打开系统设置，请手动查找" }
    fun go(a: String) { problem = ""; BuiltInShell.problem = ""
        said = if (!c.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()) "请先允许 FDS 发送通知，配对码需在通知中填写" else LauncherService.go(c, a) ?: ""
        if (said.isEmpty() && a == LauncherService.PAIR) open(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }
    val dim = MaterialTheme.colorScheme.onSurfaceVariant; val small = MaterialTheme.typography.bodySmall
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("FDS 内置服务（无需安装其他应用）", style = MaterialTheme.typography.titleSmall)
        when (state) {
            BuiltInShell.State.UNSUPPORTED -> Text("需要 Android 12 或以上版本。本机请使用下方的 Shizuku。", style = small, color = dim)
            BuiltInShell.State.UNPAIRED -> {
                Text("当前状态：未配对，仅需配对一次。")
                Text("1. 连接 Wi-Fi。如未开启开发者选项，请先在「关于手机」中连续点击「版本号」。\n2. 点击「开始配对」，进入开发者选项。\n3. 开启「USB 调试」（无需连接数据线，关闭无线调试后服务仍可运行）。\n4. 进入并开启「无线调试」，点击「使用配对码配对设备」。\n5. 保持该窗口打开，下拉通知栏，在 FDS 通知中填写 6 位配对码。", style = small, color = dim)
                Button(onClick = { go(LauncherService.PAIR) }) { Text("开始配对") }
            }
            BuiltInShell.State.OFF -> {
                Text("当前状态：已配对，未运行")
                if (lost.isNotEmpty()) Text(lost, style = small)
                Text("连接 Wi-Fi，开启「无线调试」，再点击「启动」。启动后可关闭无线调试，但需保持「USB 调试」开启（无需连接数据线），两者均关闭时服务将停止。", style = small, color = dim)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button(onClick = { go(LauncherService.START) }) { Text("启动") }; OutlinedButton(onClick = { open(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }) { Text("打开开发者选项") } }
                FlowRow { TextButton(onClick = { go(LauncherService.PAIR) }) { Text("重新配对") }; Forget { said = it } }
            }
            BuiltInShell.State.READY -> {
                Text("当前状态：✓ 正在运行"); Text("手机重启或 FDS 更新后需重新启动。\n开启下方「允许 AI 使用高级权限」后，AI 可使用独立屏幕执行任务，不占用您的屏幕。使用时向 AI 说明「在独立屏幕上执行」。", style = small, color = dim)
                if (!BuiltInShell.canWake) Text("当前运行的是旧版本服务。点击「停止」后重新启动，FDS 被系统关闭时服务可自动恢复 FDS。", style = small)
                FlowRow { TextButton(onClick = { Thread { BuiltInShell.stop() }.start() }) { Text("停止") }; Forget { said = it } }
            }
        }
        if (!usb && (state == BuiltInShell.State.OFF || state == BuiltInShell.State.READY)) { Text("「USB 调试」未开启：关闭无线调试后服务将停止。请在开发者选项中开启，无需连接数据线。", style = small, color = MaterialTheme.colorScheme.error)
            if (state == BuiltInShell.State.READY) OutlinedButton(onClick = { open(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }) { Text("打开开发者选项") } }
        if (problem.isNotEmpty()) Text(problem, style = small, color = MaterialTheme.colorScheme.error)
        if (said.isNotEmpty()) Text(said, style = small)
    }
}

@Composable
private fun Forget(done: (String) -> Unit) {
    val c = LocalContext.current
    TextButton(onClick = { app.fds.update.SensitiveConfirm.request(app.fds.update.SensitivePolicy.OPTIONAL, c, "清除配对", "将停止服务，并删除 FDS 保存在本机的密钥。系统「无线调试 → 已配对的设备」中的记录需手动删除。",
        { BuiltInShell.forget(); "已清除" }, { done(it) }) }) { Text("清除配对") }
}
