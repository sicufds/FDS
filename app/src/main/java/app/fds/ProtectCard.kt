package app.fds

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.tools.screen.FdsAccessibilityService
import app.fds.tools.screen.TouchShield
import app.fds.update.AntiMistouch
import app.fds.update.SensitiveAuth
import app.fds.update.SensitiveConfirm

/** 「AI 权限」页：防误触（三选一）和敏感确认。以前分散在「隐私与安全」里的三个开关，合在这里。 */
@Composable
internal fun ProtectCard() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    fun level() = when {
        TouchShield.enabled(context) -> 2
        AntiMistouch.on(context) -> 1
        else -> 0
    }
    var mode by remember { mutableStateOf(level()) }
    DisposableEffect(prefs) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key == TouchShield.KEY || key == AntiMistouch.KEY) mode = level()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var authOn by remember { mutableStateOf(SensitiveAuth.enabled(context)) }
    var msg by remember { mutableStateOf("") }
    fun set(m: Int) {
        if (m == 2 && FdsAccessibilityService.instance == null) { msg = "「屏蔽手触」需要先开启读屏与点击（无障碍服务）"; return }
        if (m == 2) {
            if (TouchShield.enabled(context)) return
            val service = FdsAccessibilityService.instance
            SensitiveConfirm.request(context, "开启触摸防误触",
                "手指操作将暂时受限，按住底栏 5 秒可解除。AI 执行手势期间，触摸仍可能生效。", {
                    "确认开启"
                }, { r ->
                    if (r == "确认开启" && service != null && service === FdsAccessibilityService.instance) {
                        prefs.edit().putBoolean(AntiMistouch.KEY, true).apply()
                        TouchShield.setEnabled(context, true)
                        mode = level()
                        msg = if (mode == 2) "" else "触摸防误触未开启，已保留按钮长按"
                    } else msg = if (r == "确认开启") "无障碍连接已变化，请重试" else r
                })
            return
        }
        prefs.edit().putBoolean(AntiMistouch.KEY, m >= 1).apply()
        TouchShield.setEnabled(context, false)
        mode = m; msg = ""
    }
    FdsCard {
        Text("防误触", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((i, label) in listOf("关闭", "按钮需长按", "屏蔽手触").withIndex())
                TextButton(onClick = { set(i) }) { Text(if (mode == i) "✓ $label" else label) }
        }
        Text(when (mode) {
            1 -> "「允许」「确认」按钮显示 1.5 秒后方可长按；「拒绝」可随时点击。"
            2 -> "按住底栏 5 秒解除。AI 执行手势期间仍可能误触。断线、审批或服务重启时恢复为按钮长按。"
            else -> "适用于触屏不灵敏或容易误触的情况。"
        }, style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("敏感操作用指纹或锁屏确认", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Switch(checked = authOn && SensitiveAuth.secure(context), enabled = SensitiveAuth.secure(context), onCheckedChange = { want ->
                if (want) { prefs.edit().putBoolean(SensitiveAuth.KEY, true).apply(); authOn = true }
                else SensitiveConfirm.request(context, "关闭敏感确认的身份验证",
                    "关闭后，安装更新、覆盖手机文件仅需点击「确认」。外部 AI 配对、信任作者等高风险操作仍需验证。",
                    { prefs.edit().putBoolean(SensitiveAuth.KEY, false).commit(); "已关闭" },
                    { r -> msg = r; authOn = SensitiveAuth.enabled(context) })
            })
        }
        Text(if (SensitiveAuth.secure(context)) "设置安装更新、覆盖文件时是否需要验证。"
            else "本机未设置锁屏，确认时点击「确认」即可。", style = MaterialTheme.typography.bodySmall)
        if (msg.isNotBlank()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
}
