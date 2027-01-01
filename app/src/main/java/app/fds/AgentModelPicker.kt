package app.fds

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.local.LocalModels
import app.fds.local.LocalLlm
import kotlinx.coroutines.*

@Composable
internal fun AgentModelPicker(current: String?, keyed: List<String>, label: (String?) -> String,
                             close: () -> Unit, choose: (String?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf(LocalModels.list(context)) }
    var busy by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf("") }
    var mb by remember { mutableStateOf(0L) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !busy) {
            busy = true
            mb = 0L
            hint = ""
            scope.launch {
                try {
                    val error = withContext(Dispatchers.IO) {
                        LocalModels.import(context, uri) { bytes ->
                            if ((bytes shr 20) != mb) mb = bytes shr 20
                        }
                    }
                    files = LocalModels.list(context)
                    hint = error ?: "导入成功，请选择模型进行绑定。"
                } finally { busy = false }
            }
        }
    }
    val installed = LocalLlm.installed(context)
    val missing = AgentModel.local(current) && files.none { it.name == AgentModel.fileName(current) }
    @Composable fun option(value: String?, detail: String = "") {
        Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { choose(value) }
            .heightIn(min = 48.dp).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(current == value, null, enabled = !busy)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(label(value), style = MaterialTheme.typography.bodyLarge)
                if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text("选择 AI 模型") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            option(null, "使用「模型」页的默认设置")
            HorizontalDivider()
            Text("手机本地", Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.titleSmall)
            Text("仅绑定当前智能体。模型不可用时暂停，不会自动改用云端。", style = MaterialTheme.typography.bodySmall)
            if (!installed) LocalPluginCard()
            if (missing) Text("原绑定文件已移除，请重新选择。", color = MaterialTheme.colorScheme.error)
            StarterDownload(files, busy) {
                files = LocalModels.list(context)
                hint = "校验通过，选择模型后可训练回答偏好。"
            }
            files.forEach { f -> option("local:" + f.name,
                android.text.format.Formatter.formatFileSize(context, f.length())) }
            OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = !busy,
                modifier = Modifier.fillMaxWidth()) { Text(if (busy) "已导入 $mb MB" else "导入 GGUF 权重") }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (hint.isNotEmpty()) Text(hint, style = MaterialTheme.typography.bodySmall)
            HorizontalDivider(Modifier.padding(vertical = 10.dp))
            Text("网页版与 API", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
            option("web")
            WebBrains.readySites(context).forEach { option("web:" + it.first) }
            keyed.forEach { option(it) }
            if (keyed.isEmpty()) Text("在「本机 → 密钥管理」添加 API 密钥后，服务商将显示在此处。", style = MaterialTheme.typography.bodySmall)
        } },
        confirmButton = { TextButton(enabled = !busy, onClick = close) { Text("关闭") } })
}
