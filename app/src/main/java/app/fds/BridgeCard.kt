package app.fds

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** “接入口”：看哪些应用被你允许了，随时撤销。 */
@Composable
fun BridgeCard() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var raw by remember { mutableStateOf(prefs.getString(BridgeAllow.KEY, "") ?: "") }
    val apps = BridgeAllow.parse(raw).sorted()
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("FDS 接入口", style = MaterialTheme.typography.titleMedium)
        Text(
            "其他应用可将文字传入 FDS。首次传入时需您确认，选择「始终允许」的应用列于此处，可随时撤销。传入内容仅进入「接管对话」页，由您确认后使用。",
            style = MaterialTheme.typography.bodySmall
        )
        if (apps.isEmpty()) Text("暂无始终允许的应用。", style = MaterialTheme.typography.bodySmall)
        for (a in apps) Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text(a, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = {
                raw = BridgeAllow.remove(raw, a)
                prefs.edit().putString(BridgeAllow.KEY, raw).apply()
            }) { Text("撤销") }
        }
    }
}
