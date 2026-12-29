package app.fds

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import app.fds.core.policy.BridgeCapabilityReadiness.Provider
import app.fds.core.policy.BridgeCapabilityReadiness.Status
import app.fds.core.tool.Capability
import kotlinx.coroutines.delay

/** 现在哪些能力能用、缺什么条件。只读取状态；「可用」不等于 AI 已获得授权。 */
internal object CapabilityStatus {
    enum class Fix { NONE, PERMISSIONS, ACCESSIBILITY, NOTIFICATIONS, ADVANCED }
    data class Row(val name: String, val ready: Boolean, val detail: String, val fix: Fix)

    fun name(c: Capability) = when (c) {
        Capability.LAUNCH_APPS -> "打开应用"
        Capability.ACCESSIBILITY_SERVICE -> "读取屏幕"
        Capability.ACCESSIBILITY_TOUCH -> "点击与滑动"
        Capability.ACCESSIBILITY_INPUT -> "输入文字"
        Capability.SCREEN_IMAGE -> "截图识字"
        Capability.SYSTEM_SETTINGS -> "调整系统设置"
        Capability.CLIPBOARD -> "剪贴板"
        Capability.NOTIFICATIONS -> "读取通知"
        Capability.SHIZUKU -> "高级权限"
    }

    fun fix(c: Capability, provider: Provider, status: Status): Fix = when {
        status == Status.READY || status == Status.CHECK_FAILED -> Fix.NONE
        c == Capability.SHIZUKU -> Fix.ADVANCED
        status == Status.USER_DISABLED -> Fix.PERMISSIONS
        provider == Provider.ACCESSIBILITY -> Fix.ACCESSIBILITY
        provider == Provider.NOTIFICATIONS -> Fix.NOTIFICATIONS
        else -> Fix.NONE
    }

    fun rows(c: Context): List<Row> {
        val p = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        fun on(k: String) = p.getBoolean(k, false)
        val check = DeviceCapabilityChecker({ on("allow_read") }, { on("allow_type") }, { on("allow_touch") }, { cap ->
            when (cap) {
                Capability.SYSTEM_SETTINGS -> on("allow_settings")
                Capability.CLIPBOARD -> on("allow_clipboard")
                Capability.NOTIFICATIONS -> on("allow_notif")
                Capability.SCREEN_IMAGE -> on("allow_ocr")
                Capability.SHIZUKU -> on("allow_shizuku")
                else -> false
            }
        }, { app.fds.tools.screen.A11yHealth.state(c) == app.fds.tools.screen.A11yHealth.BROKEN })
        return Capability.values().map {
            val s = check.snapshot(it)
            Row(name(it), s.available, check.explain(it) ?: "可用", fix(it, s.provider, s.status))
        }
    }
}

@Composable
internal fun CapabilityStatusSection(onOpen: (String) -> Unit) {
    val c = LocalContext.current
    var rows by remember { mutableStateOf(CapabilityStatus.rows(c)) }
    LaunchedEffect(Unit) { while (true) { delay(1500); rows = CapabilityStatus.rows(c) } }
    fun go(action: String) = try { c.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: RuntimeException) { }
    Column {
        val n = rows.count { it.ready }
        Text("当前可用 $n / ${rows.size} 项", style = MaterialTheme.typography.titleSmall)
        Text("「可用」表示系统条件已具备；AI 使用时仍按权限设置请求确认。", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (r in rows) Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text((if (r.ready) "✓ " else "✕ ") + r.name, style = MaterialTheme.typography.bodyMedium)
                if (!r.ready) Text(r.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            when (r.fix) {
                CapabilityStatus.Fix.NONE -> {}
                CapabilityStatus.Fix.PERMISSIONS -> TextButton(onClick = { onOpen("toolbox") }) { Text("去开启") }
                CapabilityStatus.Fix.ACCESSIBILITY -> TextButton(onClick = { try { app.fds.tools.screen.A11yHealth.openSettings(c) } catch (_: Throwable) { } }) { Text("去授权") }
                CapabilityStatus.Fix.NOTIFICATIONS -> TextButton(onClick = { go(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) }) { Text("去授权") }
                CapabilityStatus.Fix.ADVANCED -> TextButton(onClick = { onOpen("shizuku") }) { Text("查看") }
            }
        }
    }
}
