package app.fds

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import app.fds.core.policy.BridgeSetupNavigation
import app.fds.tools.shizuku.ShizukuShell
import app.fds.tools.shizuku.ShizukuState
import kotlinx.coroutines.delay

/** One page, one main button: it always shows the next thing to do to get advanced permissions working. */
@Composable
fun ShizukuScreen(canStartWizard: Boolean, onStartWizard: () -> Unit, onBack: () -> Unit) {
    app.fds.ProtectSelf()
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var state by remember { mutableStateOf(ShizukuShell.state(context)) }
    var allow by remember { mutableStateOf(prefs.getBoolean("allow_shizuku", false)) }
    var rootOk by remember { mutableStateOf(prefs.getBoolean("root_ok", false)) }
    var rootMsg by remember { mutableStateOf("") }
    var setupMsg by remember { mutableStateOf("") }
    var rootBusy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            state = ShizukuShell.state(context)
            delay(1000)
        }
    }

    Column(
        modifier = Modifier.systemBarsPadding().padding(24.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SkinHead("高级权限", onBack)
        Text(
            "开启后 AI 可以：强制停止应用、开关 WLAN/蓝牙/移动数据/飞行模式、列出全部应用。" +
                "每个动作仍会先问你，支付、银行类应用不会被碰。通过 Shizuku（没 root）或 Root（已 root）任选一种即可。",
            style = MaterialTheme.typography.bodySmall
        )
        // 内置启动器还不能用，只在测试包里显示
        if (context.packageName == BridgeDiagnostics.TEST_PACKAGE) BridgeGuideSection { openBridgeSetupSettings(context) }
        Text("Shizuku", style = MaterialTheme.typography.titleSmall)
        when (state) {
            ShizukuState.NOT_INSTALLED -> {
                Text("当前状态：还没有安装 Shizuku")
                Button(onClick = {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }) { Text("去下载 Shizuku") }
                Text("装好后回到这里，页面会自动刷新。", style = MaterialTheme.typography.bodySmall)
            }
            ShizukuState.NOT_RUNNING -> {
                Text("当前状态：Shizuku 已安装，但还没启动")
                Text("手动启动无需配置 AI 或打开屏幕操作权限。请在 Shizuku 中完成系统授权。", style = MaterialTheme.typography.bodySmall)
                Button(onClick = {
                    val intent = context.packageManager.getLaunchIntentForPackage(ShizukuShell.PACKAGE)
                    setupMsg = if (intent == null) {
                        "无法打开 Shizuku，请从手机桌面打开。"
                    } else {
                        try {
                            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            ""
                        } catch (_: ActivityNotFoundException) {
                            "无法打开 Shizuku，请从手机桌面打开。"
                        } catch (_: SecurityException) {
                            "系统拒绝打开 Shizuku，请由本人检查。"
                        }
                    }
                }) { Text("手动打开 Shizuku") }
                TextButton(onClick = {
                    setupMsg = openBridgeSetupSettings(context)
                }) { Text("打开系统开发者选项") }
                if (setupMsg.isNotEmpty()) Text(setupMsg, style = MaterialTheme.typography.bodySmall)
                Text(DevAuthWizard.EXPLAIN, style = MaterialTheme.typography.bodySmall)
                TextButton(enabled = canStartWizard, onClick = onStartWizard) { Text("让 AI 帮我启动（你只需要确认）") }
                if (!canStartWizard) {
                    Text("仅 AI 引导需要先在「设置」里打开「操作屏幕」并填好 API Key。", style = MaterialTheme.typography.bodySmall)
                }
            }
            ShizukuState.NO_PERMISSION -> {
                Text("当前状态：Shizuku 已启动，还没授权给 FDS")
                Button(onClick = { ShizukuShell.requestPermission() }) { Text("授权 FDS（弹出框里点允许）") }
            }
            ShizukuState.READY -> {
                Text("当前状态：✓ Shizuku 已可用")
            }
        }
        // Root: only for rooted phones. The root manager app shows its own allow box.
        Text("Root（只适用于已经 root 的手机，没有 root 请忽略）", style = MaterialTheme.typography.titleSmall)
        if (rootOk) {
            Text("Root：✓ 已授权")
            TextButton(onClick = {
                rootOk = false
                prefs.edit().putBoolean("root_ok", false).apply()
                ShizukuShell.rootEnabled = false
            }) { Text("不再使用 Root") }
        } else {
            Button(enabled = !rootBusy, onClick = {
                rootBusy = true
                rootMsg = "请在弹出的 Root 授权框里点“允许”…"
                val ui = android.os.Handler(android.os.Looper.getMainLooper())
                Thread {
                    val (ok, msg) = ShizukuShell.testRoot()
                    ui.post {
                        rootBusy = false
                        rootMsg = msg
                        if (ok) {
                            rootOk = true
                            prefs.edit().putBoolean("root_ok", true).apply()
                            ShizukuShell.rootEnabled = true
                        }
                    }
                }.start()
            }) { Text("检测并授权 Root") }
            if (rootMsg.isNotEmpty()) Text(rootMsg, style = MaterialTheme.typography.bodySmall)
        }
        if (state == ShizukuState.READY || rootOk) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("允许 AI 使用高级权限", modifier = Modifier.weight(1f))
                Switch(checked = allow, onCheckedChange = {
                    allow = it
                    prefs.edit().putBoolean("allow_shizuku", it).apply()
                })
            }
        }
        Text("手机重启后 Shizuku 需要重新启动，回到这个页面点一下按钮即可。", style = MaterialTheme.typography.bodySmall)

        Text("AI 的修改记录与还原", style = MaterialTheme.typography.titleSmall)
        var undoMsg by remember { mutableStateOf("") }
        var undoTick by remember { mutableStateOf(0) }
        val undoSummary = remember(undoTick) { app.fds.tools.shizuku.RootUndo.summary(context) }
        Text(
            "AI 通过高级权限改过的系统设置、卸载过的预装应用都会记在这里：$undoSummary。" +
                "护栏：核心系统文件、关键系统应用、锁屏安全类设置，AI 碰不了；每个动作都会先问你。",
            style = MaterialTheme.typography.bodySmall
        )
        TextButton(onClick = {
            undoMsg = "还原中…"
            Thread {
                val r = app.fds.tools.shizuku.RootUndo.restoreAll(context)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    undoMsg = r
                    undoTick++
                }
            }.start()
        }) { Text("一键还原 AI 做过的修改") }
        if (undoMsg.isNotEmpty()) Text(undoMsg, style = MaterialTheme.typography.bodySmall)
    }
}

/** Called only from the user's settings-page tap; does not change any Android setting. */
private fun openBridgeSetupSettings(context: Context): String {
    val result = BridgeSetupNavigation.open { destination ->
        val action = when (destination) {
            BridgeSetupNavigation.Destination.DEVELOPER_OPTIONS -> Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
            BridgeSetupNavigation.Destination.SYSTEM_SETTINGS -> Settings.ACTION_SETTINGS
        }
        try {
            context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            BridgeSetupNavigation.Status.OPENED
        } catch (_: ActivityNotFoundException) {
            BridgeSetupNavigation.Status.UNAVAILABLE
        } catch (_: SecurityException) {
            BridgeSetupNavigation.Status.BLOCKED
        } catch (_: RuntimeException) {
            BridgeSetupNavigation.Status.FAILED
        }
    }
    return when (result.status) {
        BridgeSetupNavigation.Status.OPENED -> when (result.destination) {
            BridgeSetupNavigation.Destination.DEVELOPER_OPTIONS -> ""
            BridgeSetupNavigation.Destination.SYSTEM_SETTINGS -> "已打开系统设置，请自行查找开发者选项。"
        }
        BridgeSetupNavigation.Status.UNAVAILABLE -> "找不到系统设置入口，请手动检查。"
        BridgeSetupNavigation.Status.BLOCKED -> "系统拒绝打开此设置，FDS 不会尝试绕过。"
        BridgeSetupNavigation.Status.FAILED -> "打开设置失败，请手动检查。"
    }
}
