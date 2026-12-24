package app.fds

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 露米刚才做了什么：用人话列出每个任务做过的动作（比原始日志好读）。 */
@Composable
fun JournalScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var entries by remember { mutableStateOf(Journal.load(prefs).reversed()) }
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .systemBarsPadding()
            .padding(24.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("${PersonaStore.shown}做了什么", style = MaterialTheme.typography.headlineSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onBack) { Text("返回") }
            TextButton(onClick = { Journal.clear(prefs); entries = emptyList() }) { Text("清空") }
        }
        Text("每次任务一条，最近 40 条，只存在这部手机上。想查技术细节请看“设置 → 日志”。", style = MaterialTheme.typography.bodySmall)
        Text("用量（token）", style = MaterialTheme.typography.titleSmall)
        Text(Usage.summary(prefs), style = MaterialTheme.typography.bodySmall)
        if (entries.isEmpty()) Text("（还没有记录）", style = MaterialTheme.typography.bodyMedium)
        for (e in entries) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(fmt.format(Date(e.time)) + "　你说：" + e.task, style = MaterialTheme.typography.titleSmall)
                if (e.steps.isEmpty()) Text("　只聊天，没有操作手机。", style = MaterialTheme.typography.bodySmall)
                for ((i, s) in e.steps.withIndex()) Text("　" + (i + 1) + ". " + s, style = MaterialTheme.typography.bodySmall)
                Text("　结果：" + e.result, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
