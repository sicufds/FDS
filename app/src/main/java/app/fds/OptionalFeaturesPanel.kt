package app.fds

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 1.9.190：可选功能页。不成熟的功能都在这里开关，以后逐个变成按需下载的模块。 */
@Composable
fun OptionalFeaturesPanel(onChanged: (String, Boolean) -> Unit = { _, _ -> }) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("可选功能", fontSize = 20.sp, style = MaterialTheme.typography.titleLarge)
        Text("这些功能默认关闭。关掉后，AI 看不到、也调不了它们的工具，定时任务也一起停。以后会变成可下载的模块，不用就不占空间。",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (f in OptionalFeatures.ALL) {
            var on by remember(f.id) { mutableStateOf(OptionalFeatures.isOn(ctx, f.id)) }
            Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(f.name, fontSize = 16.sp)
                        Text(f.desc, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("包含工具：" + f.tools.joinToString("、"), fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
                    }
                    Switch(checked = on, onCheckedChange = {
                        on = it; OptionalFeatures.set(ctx, f.id, it); onChanged(f.id, it)
                    })
                }
            }
        }
    }
}
