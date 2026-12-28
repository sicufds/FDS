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
    fun open(action: String) = try { c.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) { said = "打不开系统设置，请手动去找" }
    fun go(a: String) { problem = ""; BuiltInShell.problem = ""
        said = if (!c.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()) "先允许 FDS 发通知：配对码要在通知里填" else LauncherService.go(c, a) ?: ""
        if (said.isEmpty() && a == LauncherService.PAIR) open(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }
    val dim = MaterialTheme.colorScheme.onSurfaceVariant; val small = MaterialTheme.typography.bodySmall
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("FDS 自带（不用装别的）", style = MaterialTheme.typography.titleSmall)
        when (state) {
            BuiltInShell.State.UNSUPPORTED -> Text("需要安卓 12 以上。这台手机请用下面的 Shizuku。", style = small, color = dim)
            BuiltInShell.State.UNPAIRED -> {
                Text("当前状态：还没配对。只要配对一次。")
                Text("1. 连上 Wi-Fi。没开过开发者选项的，先到「关于手机」连点「版本号」。\n2. 点下面的「开始配对」，会打开开发者选项。\n3. 打开「USB 调试」（不用插线，这样以后关掉无线调试，服务也不会停）。\n4. 进「无线调试」，打开它，再点「使用配对码配对设备」。\n5. 别离开那个窗口，下拉通知栏，在 FDS 的通知里填 6 位配对码。", style = small, color = dim)
                Button(onClick = { go(LauncherService.PAIR) }) { Text("开始配对") }
            }
            BuiltInShell.State.OFF -> {
                Text("当前状态：已配对，没有运行")
                if (lost.isNotEmpty()) Text(lost, style = small)
                Text("连上 Wi-Fi，打开「无线调试」，再点启动。启动后可以关掉无线调试，但「USB 调试」要一直开着（不用插线），两个都关掉服务就会停。", style = small, color = dim)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button(onClick = { go(LauncherService.START) }) { Text("启动") }; OutlinedButton(onClick = { open(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }) { Text("打开开发者选项") } }
                FlowRow { TextButton(onClick = { go(LauncherService.PAIR) }) { Text("重新配对") }; Forget { said = it } }
            }
            BuiltInShell.State.READY -> {
                Text("当前状态：✓ 正在运行"); Text("手机重启、FDS 更新后要再启动一次。\n打开下面的「允许 AI 使用高级权限」后，AI 可以另开一块自己的屏幕做事，不占你的屏幕：对它说「在你自己的屏幕上做」。", style = small, color = dim)
                FlowRow { TextButton(onClick = { Thread { BuiltInShell.stop() }.start() }) { Text("停止") }; Forget { said = it } }
            }
        }
        if (!usb && (state == BuiltInShell.State.OFF || state == BuiltInShell.State.READY)) { Text("「USB 调试」没有打开：一关掉无线调试，服务就会跟着停。到开发者选项里打开它，不用插线。", style = small, color = MaterialTheme.colorScheme.error)
            if (state == BuiltInShell.State.READY) OutlinedButton(onClick = { open(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }) { Text("打开开发者选项") } }
        if (problem.isNotEmpty()) Text(problem, style = small, color = MaterialTheme.colorScheme.error)
        if (said.isNotEmpty()) Text(said, style = small)
    }
}

@Composable
private fun Forget(done: (String) -> Unit) {
    val c = LocalContext.current
    TextButton(onClick = { app.fds.update.SensitiveConfirm.request(app.fds.update.SensitivePolicy.OPTIONAL, c, "清除配对", "会停止服务，并删除 FDS 保存在本机的钥匙。系统「无线调试 → 已配对的设备」里的那一条要你自己删。",
        { BuiltInShell.forget(); "已清除" }, { done(it) }) }) { Text("清除配对") }
}
