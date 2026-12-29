package app.fds

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** 「接管对话」：把别的 AI 里的对话交给 FDS，提炼成交接单，确认后接着做。 */
@Composable
fun HandoverCard(fa: FdsApp, running: Boolean, onContinue: (String) -> Unit) {
    val ctx = fa as Context
    val prefs = remember { ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var raw by remember { mutableStateOf(prefs.getString("handover_pending", "") ?: "") }
    var sheet by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var needConsent by remember { mutableStateOf(false) }
    val ui = remember { android.os.Handler(android.os.Looper.getMainLooper()) }

    // 别的应用（或分享）把内容放进来时，卡片自动接住（FDS 已经开着的情况也行）
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1000)
            if (raw.isBlank() && sheet.isEmpty() && !busy) {
                val p = prefs.getString("handover_pending", "") ?: ""
                if (p.isNotBlank()) { raw = p; status = "" }
            }
        }
    }

    fun digest(allowSensitive: Boolean) {
        if (busy || raw.isBlank()) return
        busy = true; needConsent = false; status = "正在整理…"
        val src = raw
        Thread {
            var err: String? = null
            var out: String? = null
            try {
                val parts = Handover.chunks(src)
                var material = src
                if (parts.size > 1) {
                    val notes = ArrayList<String>()
                    for ((i, p) in parts.withIndex()) {
                        ui.post { status = "正在整理… ${i + 1}/${parts.size}" }
                        val r = Talk.ask(fa, Handover.SYSTEM, Handover.partPrompt(p, i + 1, parts.size), "接管对话", false, allowSensitive)
                        if (r.text == null) { err = r.error ?: "failed"; break }
                        notes.add(r.text.trim())
                    }
                    material = notes.joinToString("\n---\n")
                }
                if (err == null) {
                    val r = Talk.ask(fa, Handover.SYSTEM, Handover.sheetPrompt(material), "接管对话", false, allowSensitive)
                    if (r.text == null) err = r.error ?: "failed" else out = r.text.trim()
                }
            } catch (e: Throwable) { err = "failed" }
            ui.post {
                busy = false
                when {
                    out != null -> { sheet = out; status = "整理完成，请核对，可直接编辑。" }
                    err == "nomodel" -> status = "未设置 AI。请先在「模型」页配置云端密钥或导入本地模型。"
                    err == "sensitive" -> { status = "对话含敏感词（如密码、银行卡），默认不发送至云端。"; needConsent = true }
                    else -> status = "整理失败，请稍后重试。"
                }
            }
        }.start()
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("接管对话", style = MaterialTheme.typography.titleMedium)
            Text(
                "在豆包、DeepSeek、GPT、Claude 等应用中复制对话后，返回此处点击「接管」。FDS 将整理为交接单，经您确认后继续执行。也可在对应应用中点击「分享」并选择 FDS。",
                style = MaterialTheme.typography.bodySmall
            )
            Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(enabled = !busy, onClick = {
                    val t = try {
                        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                            .primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty().trim()
                    } catch (e: Exception) { "" }
                    if (t.isBlank()) status = "剪贴板中没有文字，请先在对应应用中复制对话。"
                    else { raw = t; sheet = ""; status = "" }
                }) { Text("接管剪贴板中的对话") }
            }
            if (raw.isNotBlank()) {
                Text(
                    "已接收 ${raw.length} 字，整理预计消耗 ${Handover.estimateTokens(raw.take(Handover.CHUNK * Handover.MAX_CHUNKS)) } token。",
                    style = MaterialTheme.typography.bodySmall
                )
                if (sheet.isEmpty()) Row {
                    TextButton(enabled = !busy, onClick = { digest(false) }) { Text("整理为交接单") }
                    TextButton(enabled = !busy, onClick = { raw = ""; prefs.edit().remove("handover_pending").apply(); status = "" }) { Text("取消") }
                }
            }
            if (needConsent) TextButton(onClick = { digest(true) }) { Text("已知悉，仍发送至云端") }
            if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
            if (sheet.isNotEmpty()) {
                OutlinedTextField(modifier = Modifier.fillMaxWidth(), value = sheet, onValueChange = { sheet = it })
                Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(enabled = !running && !busy, onClick = {
                        prefs.edit().remove("handover_pending").apply()
                        val s = sheet; raw = ""; sheet = ""; status = ""
                        onContinue(Handover.continuePrompt(s))
                    }) { Text("按此继续执行") }
                    TextButton(onClick = {
                        val r = fa.core.memory.addFactByUser(Handover.memoryLine(sheet))
                        status = if (r == MemoryStore.AddResult.OK) "已保存至记忆库" else "保存失败（$r）"
                    }) { Text("仅保存至记忆") }
                    TextButton(onClick = { raw = ""; sheet = ""; status = ""; prefs.edit().remove("handover_pending").apply() }) { Text("取消") }
                }
                if (running) Text("当前有任务正在运行，请在结束后继续。", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
