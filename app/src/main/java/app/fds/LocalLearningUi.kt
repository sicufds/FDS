package app.fds

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.local.*
import kotlinx.coroutines.*

@Composable
internal fun StarterDownload(files: List<java.io.File>, importing: Boolean, done: () -> Unit) {
    val context = LocalContext.current.applicationContext
    LaunchedEffect(Unit) { app.fds.net.Downloads.init(context) }
    val all = app.fds.net.Downloads.items
    // 在别的页面时下完的，回来也要刷新列表
    val ready = StarterModel.Choice.values().count { m -> all.any { it.id == StarterModel.id(m) && it.phase == app.fds.net.Downloads.Phase.DONE } }
    val before = remember { mutableIntStateOf(ready) }
    LaunchedEffect(ready) { if (ready > before.intValue) done(); before.intValue = ready }
    val choices = StarterModel.Choice.values().filter { choice -> files.none { it.name == choice.file } }
    if (choices.isEmpty()) return
    Text("直接下载 · Qwen2.5", style = MaterialTheme.typography.titleSmall)
    for (model in choices) {
        val now = all.firstOrNull { it.id == StarterModel.id(model) && it.phase != app.fds.net.Downloads.Phase.DONE }
        if (now != null) app.fds.net.DownloadRow(now)
        else OutlinedButton(enabled = !importing, modifier = Modifier.fillMaxWidth(), onClick = { StarterModel.start(context, model) }) { Text(model.label) }
    }
    Text("来自 Hugging Face，建议使用 Wi-Fi。后台下载，可离开本页；中断后自动续传。", style = MaterialTheme.typography.bodySmall)
}

@Composable
internal fun LearningDialog(agent: String, model: String, llm: LocalLlm, close: () -> Unit) {
    val context = LocalContext.current
    val profile = remember(agent, model) { StyleProfile(context, agent, model) }
    val scope = rememberCoroutineScope()
    var question by remember { mutableStateOf("") }
    var count by remember { mutableIntStateOf(profile.count) }
    var enabled by remember { mutableStateOf(profile.enabled) }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    val available = llm.canTrain()
    AlertDialog(properties = TypedDialog, onDismissRequest = { if (!busy) close() }, title = { Text("回答偏好") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("仅用于此智能体和 $model · 已训练 $count 次", style = MaterialTheme.typography.bodySmall)
            Text("输入常用问题并选择偏好的回答方式。FDS 在本机学习类似问题的偏好，不保存原问题，不修改 GGUF 底模。")
            if (!available) {
                Text("训练需要本地模型插件 1.0.2 或以上版本。安装后请重新打开本页。")
                LocalPluginCard()
            } else {
                OutlinedTextField(question, { question = it.take(512); msg = "" }, enabled = !busy,
                    label = { Text("例如：如何安装插件？") }, maxLines = 4)
                if (question.isNotBlank()) Text("当前预测 · " + (profile.preview(question) ?: "暂无明显偏好"))
                StyleFeatures.labels.chunked(2).forEachIndexed { row, labels ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        labels.forEachIndexed { col, label ->
                            OutlinedButton(modifier = Modifier.weight(1f), enabled = !busy && question.any { it.isLetterOrDigit() },
                                onClick = {
                                    busy = true
                                    confirm = false
                                    scope.launch {
                                        try {
                                            withContext(Dispatchers.IO) { profile.train(llm, question, row * 2 + col) }
                                            count = profile.count
                                            enabled = true
                                            msg = "已学习「$label」，可输入其他问题验证"
                                        } catch (_: Exception) { msg = "训练未完成，请检查插件或稍后重试" }
                                        finally { busy = false }
                                    }
                                }) { Text(label) }
                        }
                    }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (msg.isNotBlank()) Text(msg, color = MaterialTheme.colorScheme.primary)
            if (count > 0) {
                Row {
                    Text("在本地回答中使用偏好", Modifier.weight(1f))
                    Switch(checked = enabled, enabled = !busy, onCheckedChange = { enabled = it; profile.enable(it) })
                }
                if (confirm) Text("清除后无法恢复，仅影响该智能体的当前模型。")
                TextButton(enabled = !busy, onClick = {
                    if (confirm) {
                        profile.reset()
                        enabled = false
                        count = 0
                        msg = "已清除偏好"
                        confirm = false
                    } else confirm = true
                }) { Text(if (confirm) "确认清除" else "重置偏好") }
            }
        } }, confirmButton = { TextButton(enabled = !busy, onClick = close) { Text("完成") } })
}