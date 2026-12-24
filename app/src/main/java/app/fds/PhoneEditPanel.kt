package app.fds

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fds.core.kernel.fs.PhoneDirect

/**
 * 1.9.187：直接改手机里的文件（不再复制到工作区）。
 * 走 GPT 的 PhoneDirect 内核：读原文 → 改 → 预览差异 → 系统确认（指纹/锁屏密码）→ 原位写入，写前只备份这一个文件。
 * 当前内核只开放已有的 UTF-8 文本文件，原文和结果各不超过 1MB。界面不自己写文件，写入和撤回全部由内核授权。
 */
@Composable
fun PhoneEditPanel(initialPath: String = "") {
    val c = LocalContext.current
    val ui = remember { Handler(Looper.getMainLooper()) }
    var path by remember { mutableStateOf(initialPath) }
    var source by remember { mutableStateOf<PhoneDirect.Source?>(null) }
    var text by remember { mutableStateOf("") }
    var plan by remember { mutableStateOf<PhoneDirect.Plan?>(null) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var tick by remember { mutableStateOf(0) }
    var history by remember { mutableStateOf<List<PhoneDirect.Record>>(emptyList()) }

    fun io(work: () -> Unit) {
        if (busy) return
        busy = true
        Thread { try { work() } catch (e: Throwable) { ui.post { msg = "没做成：" + (e.message ?: e.javaClass.simpleName) } } finally { ui.post { busy = false } } }.start()
    }
    LaunchedEffect(tick) { Thread { val h = try { PhoneDirect.history(c) } catch (e: Throwable) { emptyList() }; ui.post { history = h } }.start() }

    PanelTitle("直接改手机里的文件")
    Text("不用复制到工作区。保存前会先给你看改了什么，再用指纹或锁屏密码确认；只备份这一个文件，随时能撤回。目前支持 1MB 以内的文字文件。",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedTextField(value = path, onValueChange = { path = it; source = null; plan = null }, singleLine = true,
        label = { Text("文件路径，如 Download/notes.txt") }, shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
    TextButton(onClick = { io {
        val s = PhoneDirect.readSource(c, path.trim('\n'))
        ui.post { source = s; text = s.text; plan = null; msg = "已打开：" + s.path }
    } }) { Text(if (busy) "稍等…" else "打开") }

    source?.let { s ->
        OutlinedTextField(value = text, onValueChange = { text = it; plan = null }, shape = RoundedCornerShape(16.dp),
            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 360.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(enabled = text != s.text, onClick = { io {
                val p = PhoneDirect.preview(c, s, text)
                ui.post { plan = p; msg = "" }
            } }) { Text("看看改了什么") }
            TextButton(onClick = { text = s.text; plan = null }) { Text("还原") }
        }
        if (text != s.text) DiffSummary(s.text, text)
    }

    plan?.let { p ->
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Column(Modifier.padding(12.dp)) {
                for (ch in p.changes) Text(ch.path + "：" + StorageUsage.human(ch.beforeBytes) + " → " + StorageUsage.human(ch.afterBytes),
                    style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text("会先备份原件，约 " + StorageUsage.human(PhoneDirect.estimateBackupBytes(p)), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = {
                    PhoneDirect.requestCommit(c, p) { r -> msg = r; plan = null; source = null; tick++ }
                }) { Text("确认保存（需要指纹或锁屏密码）") }
            }
        }
    }
    if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)

    if (history.isNotEmpty()) {
        Text("最近直接改过的", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 12.dp))
        val fmt = remember { java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA) }
        for (r in history.sortedByDescending { it.time }.take(10)) Row(Modifier.fillMaxWidth()) {
            Text(fmt.format(java.util.Date(r.time)) + " · " + r.paths.joinToString("、") { it.substringAfterLast('/') } +
                (if (r.undone) "（已撤回）" else if (r.pending) "（待核实）" else ""),
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(top = 12.dp))
            if (!r.undone && !r.pending) TextButton(onClick = { io {
                val p = PhoneDirect.previewUndo(c, r.id)
                ui.post { PhoneDirect.requestCommit(c, p) { res -> msg = res; tick++ } }
            } }) { Text("撤回") }
        }
    }
}

/** 按行比较，只列出变了的行（最多 30 处）。 */
@Composable
private fun DiffSummary(before: String, after: String) {
    val a = before.lines(); val b = after.lines()
    val n = maxOf(a.size, b.size)
    val diffs = (0 until n).filter { a.getOrNull(it) != b.getOrNull(it) }
    Text("改了 " + diffs.size + " 行", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
    for (i in diffs.take(30)) {
        a.getOrNull(i)?.let { Text("− " + (i + 1) + "：" + it.take(120), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.error) }
        b.getOrNull(i)?.let { Text("+ " + (i + 1) + "：" + it.take(120), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.primary) }
    }
    if (diffs.size > 30) Text("…还有 " + (diffs.size - 30) + " 行", style = MaterialTheme.typography.bodySmall)
}
