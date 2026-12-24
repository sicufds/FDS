package app.fds

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * FDS 接入口（第 1 层）：别的应用用 Intent 把文字交给 FDS（协议见 docs/bridge-protocol.md）。
 * 第一次必须由用户点同意；被允许“总是”的应用以后直接放行。
 * 收到的内容只放进“接管对话”页，由用户看过、确认后才会交给 AI，不会直接去操作手机。
 */
class BridgeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent?.getStringExtra("text")?.trim().orEmpty().take(20_000)
        val title = intent?.getStringExtra("title")?.take(200)
        // 1.9.26：referrer 可以被调用方自己伪造，不能当身份。只信系统给的启动方包名（Android 14+）；拿不到就每次都问。
        val caller = if (android.os.Build.VERSION.SDK_INT >= 34) try { launchedFromPackage } catch (e: Throwable) { null } else null
        val prefs = getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        if (text.isEmpty()) { finish(); return }
        if (BridgeAllow.isAllowed(prefs.getString(BridgeAllow.KEY, ""), caller)) { accept(text, title, caller!!); return }
        val label = caller ?: "未知应用"
        Look.load(this)
        setContent {
            FdsTheme {
                Surface(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.systemBarsPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("有应用想把内容交给 FDS", style = MaterialTheme.typography.titleMedium)
                        Text("来自：$label", style = MaterialTheme.typography.bodyMedium)
                        Text("内容开头：" + text.take(200) + (if (text.length > 200) "…" else ""), style = MaterialTheme.typography.bodySmall)
                        Text("同意后只会放进 FDS 的“接管对话”页，由你看过再决定；它不能直接让 FDS 操作你的手机。", style = MaterialTheme.typography.bodySmall)
                        Button(onClick = { accept(text, title, label) }) { Text("允许这一次") }
                        if (caller != null) TextButton(onClick = {
                            prefs.edit().putString(BridgeAllow.KEY, BridgeAllow.add(prefs.getString(BridgeAllow.KEY, ""), caller)).apply()
                            accept(text, title, caller)
                        }) { Text("以后都允许这个应用") }
                        TextButton(onClick = { finish() }) { Text("拒绝") }
                    }
                }
            }
        }
    }

    private fun accept(text: String, title: String?, from: String) {
        getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit()
            .putString("handover_pending", BridgeAllow.pendingText(title, text, from)).apply()
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}
