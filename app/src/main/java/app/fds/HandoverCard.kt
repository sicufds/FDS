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
        busy = true; needConsent = false; status = "整理中…"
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
                        ui.post { status = "整理中… ${i + 1}/${parts.size}" }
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
                    out != null -> { sheet = out; status = "整理好了。请看一遍，可以直接改。" }
                    err == "nomodel" -> status = "还没有设置 AI。请先在“模型”里设置云端 Key 或导入本地模型。"
                    err == "sensitive" -> { status = "对话里有敏感词（如密码、银行卡），默认不发给云端。"; needConsent = true }
                    else -> status = "整理失败了，请稍后再试。"
                }
            }
        }.start()
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("接管对话", style = MaterialTheme.typography.titleMedium)
            Text(
                "在豆包、DeepSeek、GPT、Claude 等 App 里把对话复制下来，回这里点“接管”。FDS 会整理成交接单，你确认后由 FDS 接着做（记忆和工具归 FDS，AI 只负责想）。也可以在那边点“分享”选 FDS。",
                style = MaterialTheme.typography.bodySmall
            )
            Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(enabled = !busy, onClick = {
                    val t = try {
                        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                            .primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty().trim()
                    } catch (e: Exception) { "" }
                    if (t.isBlank()) status = "剪贴板里没有文字。先去那个 App 复制对话。"
                    else { raw = t; sheet = ""; status = "" }
                }) { Text("接管剪贴板里的对话") }
            }
            if (raw.isNotBlank()) {
                Text(
                    "收到 ${raw.length} 字，整理约用 ${Handover.estimateTokens(raw.take(Handover.CHUNK * Handover.MAX_CHUNKS)) } token（这可能会额外消耗你的额度）。",
                    style = MaterialTheme.typography.bodySmall
                )
                if (sheet.isEmpty()) Row {
                    TextButton(enabled = !busy, onClick = { digest(false) }) { Text("整理成交接单") }
                    TextButton(enabled = !busy, onClick = { raw = ""; prefs.edit().remove("handover_pending").apply(); status = "" }) { Text("取消") }
                }
            }
            if (needConsent) TextButton(onClick = { digest(true) }) { Text("我知道了，仍然发给云端") }
            if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
            if (sheet.isNotEmpty()) {
                OutlinedTextField(modifier = Modifier.fillMaxWidth(), value = sheet, onValueChange = { sheet = it })
                Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(enabled = !running && !busy, onClick = {
                        prefs.edit().remove("handover_pending").apply()
                        val s = sheet; raw = ""; sheet = ""; status = ""
                        onContinue(Handover.continuePrompt(s))
                    }) { Text("按它继续做") }
                    TextButton(onClick = {
                        val r = fa.core.memory.addFactByUser(Handover.memoryLine(sheet))
                        status = if (r == MemoryStore.AddResult.OK) "已存进记忆库" else "没能记住（$r）"
                    }) { Text("只存进记忆") }
                    TextButton(onClick = { raw = ""; sheet = ""; status = ""; prefs.edit().remove("handover_pending").apply() }) { Text("取消") }
                }
                if (running) Text("现在有任务在跑，等它结束再继续。", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
