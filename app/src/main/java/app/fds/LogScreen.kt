package app.fds

import android.content.Context
import android.content.Intent
import android.os.Environment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

/** 把文字存成 txt 并打开系统分享（可以存到文件、发给别人）。 */
internal fun shareTxt(c: Context, name: String, text: String): Boolean = try {
    val dir = File(c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: c.cacheDir, "logs").also { it.mkdirs() }
    val f = File(dir, name.replace(Regex("""[^\w一-龥.-]"""), "_").take(60) + ".txt")
    BoundedLogs.export(f, text)
    val uri = androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".fileprovider", f)
    c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, f.name)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "导出日志").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (e: Exception) { false }

/**
 * 任务记录：按任务分开，最新的在上；长期项目是它的另一栏。每个任务先看小结和可疑的地方；
 * 点开看过程；「导出 txt」带上完整过程，发给别人排查用。
 */
@Composable
fun LogScreen(log: ActivityLog, initialTask: Pair<String, String>? = null, canAsk: Boolean = false, onAsk: (String) -> Unit = {}, onBack: () -> Unit) {
    val context = LocalContext.current
    // 长期项目也在这一页：左边是做过的任务，右边是项目
    var projects by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val tabs: @Composable () -> Unit = {
        val n = remember { try { Projects.list(context).size } catch (e: Exception) { 0 } }
        SkinTabs(listOf(false to "任务", true to if (n > 0) "项目 $n" else "项目"), projects) { projects = it }
    }
    if (projects) { ProjectsScreen(canAsk, onAsk, tabs, onBack); return }
    var text by remember { mutableStateOf(log.readAll()) }
    var kind by remember { mutableStateOf(0) }
    var focus by remember(initialTask) { mutableStateOf(initialTask) }
    val tasks = remember(text, kind, focus) {
        LogTasks.grouped(LogTasks.split(text)).filter {
            val selected = focus
            if (selected != null) it.start == selected.first && it.title == selected.second
            else kind == 0 || (kind == 1 && !it.isChat) || (kind == 2 && it.isChat)
        }.reversed()
    }
    var open by remember { mutableStateOf(-1) }
    var msg by remember { mutableStateOf("") }
    var managing by remember { mutableStateOf(false) }
    var askClear by remember { mutableStateOf(false) }
    var askDel by remember { mutableStateOf<Pair<String, String>?>(null) }
    val ver = remember { try { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "" } catch (e: Exception) { "" } }
    Column(
        modifier = Modifier.systemBarsPadding().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SkinHead(if (focus == null) "任务记录" else "任务详情", onBack)
        if (focus == null) tabs()
        Text("记录仅保存在本机", style = Type.small, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = { text = log.readAll(); msg = ""; open = -1; askDel = null }) { Text("刷新") }
            if (focus != null) TextButton(onClick = { focus = null; open = -1; askDel = null }) { Text("全部日志") }
            else TextButton(onClick = { managing = !managing; askClear = false }) { Text(if (managing) "收起管理" else "管理") }
        }
        if (managing && focus == null) Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(enabled = tasks.isNotEmpty(), onClick = {
                val all = tasks.reversed().joinToString("\n\n" + "═".repeat(20) + "\n\n") { LogTasks.export(it, ver) }
                if (!shareTxt(context, "FDS日志_" + listOf("全部", "执行", "闲聊")[kind], all)) msg = "导出失败"
            }) { Text("导出" + listOf("全部", "执行", "闲聊")[kind]) }
            if (!askClear) TextButton(onClick = { askClear = true }) { Text("清空日志") }
            else TextButton(onClick = { log.clear(); text = ""; askClear = false; open = -1 }) {
                Text("确定清空", color = MaterialTheme.colorScheme.error)
            }
        }
        if (focus == null) Row(Modifier.horizontalScroll(rememberScrollState())) {
            for ((k, label) in listOf("全部", "执行", "闲聊").withIndex()) androidx.compose.material3.FilterChip(
                selected = kind == k, onClick = { kind = k; open = -1; askDel = null },
                label = { Text(label) }, modifier = Modifier.padding(end = 6.dp)
            )
        }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        if (tasks.isEmpty()) Text(if (focus == null) "暂无任务日志" else "这条记录已不在本机日志中，可查看全部日志。", style = MaterialTheme.typography.bodySmall)
        for ((i, t) in tasks.withIndex()) {
            FdsCard {
                Column(Modifier.fillMaxWidth().clickable { open = if (open == i) -1 else i }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(t.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 2)
                        Text(if (t.result.isBlank()) "未记录结果" else "有结果", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val result = LogTasks.userPreview(t.result)
                    if (result.isNotEmpty()) Text(result, style = MaterialTheme.typography.bodyMedium, maxLines = 3)
                    Text(t.start + " · " + LogTasks.duration(t.seconds), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(if (open == i) "收起执行详情" else "查看执行详情", style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 8.dp))
                }
                if (open == i) {
                    if (t.result.isNotBlank()) SelectionContainer { Text(t.result, style = MaterialTheme.typography.bodySmall) }
                    Text(LogTasks.summary(t), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val hints = remember(t) { LogTasks.hints(t) }
                    for (h in hints) Text("⚠ " + h, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        TextButton(onClick = { if (!shareTxt(context, "FDS日志_" + t.start.replace(' ', '_').replace(':', '-'), LogTasks.export(t, ver))) msg = "导出失败" }) { Text("导出 txt") }
                        TextButton(onClick = { copyText(context, LogTasks.export(t, ver)); msg = "" }) { Text("复制") }
                        val taskKey = t.start to t.title
                        if (askDel != taskKey) TextButton(onClick = { askDel = taskKey }) { Text("删除日志") }
                        else TextButton(onClick = {
                            if (t.parts.isEmpty()) log.removeTask(t.start, t.title) else t.parts.forEach { p -> log.removeTask(p.start, p.title) }
                            text = log.readAll(); askDel = null; open = -1
                        }) { Text("确定删除", color = MaterialTheme.colorScheme.error) }
                    }
                    val shown = t.entries.takeLast(300)
                    if (t.entries.size > shown.size) Text("只显示最后 300 条，全部内容请导出", style = MaterialTheme.typography.labelSmall)
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            for (e in shown) Text(e.stamp.substringAfter(' ') + "  " + e.text.take(400), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp,
                                color = if (e.text.contains(" → 失败") || e.text.contains("没等到")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        }
    }
}
