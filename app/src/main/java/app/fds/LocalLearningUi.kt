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
    val scope = rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    var mb by remember { mutableStateOf(0L) }
    var error by remember { mutableStateOf("") }
    val choices = StarterModel.Choice.values().filter { choice -> files.none { it.name == choice.file } }
    if (choices.isEmpty() && job == null) return
    if (job == null) {
        Text("直接下载 · Qwen2.5", style = MaterialTheme.typography.titleSmall)
        for (model in choices) OutlinedButton(enabled = !importing, modifier = Modifier.fillMaxWidth(), onClick = {
            error = ""
            mb = 0L
            job = scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        StarterModel.download(context, model) { size ->
                            ensureActive()
                            mb = size / 1_000_000L
                        }
                    }
                    done()
                } catch (_: CancellationException) { error = "已取消下载" }
                catch (e: IllegalStateException) { error = e.message ?: "下载失败" }
                catch (_: Exception) { error = "无法下载，请检查网络和可用空间，或导入 GGUF 文件。" }
                finally { job = null }
            }
        }) { Text(model.label) }
        Text("来自 Hugging Face · 建议使用 Wi-Fi，下载时请留在此页。", style = MaterialTheme.typography.bodySmall)
    } else {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton(onClick = { job?.cancel() }) { Text("已下载 $mb MB · 取消") }
    }
    if (error.isNotBlank()) Text(error, style = MaterialTheme.typography.bodySmall)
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
            Text("输入常问的问题，点一种喜欢的回答方式。手机会学习类似问题的偏好，不保存原问题，不修改 GGUF 底模。")
            if (!available) {
                Text("训练需要本地模型插件 1.0.2 或以上。安装后请重新打开此页。")
                LocalPluginCard()
            } else {
                OutlinedTextField(question, { question = it.take(512); msg = "" }, enabled = !busy,
                    label = { Text("例如，怎么安装插件？") }, maxLines = 4)
                if (question.isNotBlank()) Text("当前预测 · " + (profile.preview(question) ?: "还没有明显偏好"))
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
                                            msg = "已学习「$label」，可以换一个问题试试"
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
                    Text("本地回答使用偏好", Modifier.weight(1f))
                    Switch(checked = enabled, enabled = !busy, onCheckedChange = { enabled = it; profile.enable(it) })
                }
                if (confirm) Text("清除后无法恢复，只影响此智能体的当前模型。")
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