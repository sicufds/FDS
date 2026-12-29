package app.fds

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.io.File

/**
 * 1.9.166：存储统一管理。每一块一张卡片：占了多少（带比例条）、是什么、能做什么（清理 / 上限），全在这一页。
 * 以前上限在一处、清理在另一处、有的块根本看不到。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StorageCard() {
    val context = LocalContext.current
    val ui = remember { Handler(Looper.getMainLooper()) }
    var rows by remember { mutableStateOf<List<StorageUsage.Row>?>(null) }
    var tick by remember { mutableStateOf(0) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var askUndoClear by remember { mutableStateOf(false) }

    LaunchedEffect(tick) {
        Thread {
            val r = StorageUsage.scan(context)
            ui.post { rows = r }
        }.start()
    }
    fun job(work: () -> String) {
        if (busy) return
        busy = true
        Thread {
            val m = try { work() } catch (e: Throwable) { "操作失败：" + (e.message ?: "") }
            ui.post { msg = m; busy = false; tick++ }
        }.start()
    }

    var showBin by remember { mutableStateOf(false) }
    if (showBin) RecyclePage { showBin = false; job { "" } }
    Text("存储与数据", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    app.fds.net.DownloadList()
    val list = rows
    if (list == null) { Text("正在计算…", style = MaterialTheme.typography.bodySmall); return }
    val total = list.sumOf { it.bytes }
    val free = try { context.filesDir.usableSpace } catch (e: Throwable) { 0L }
    Text("FDS 占用 " + StorageUsage.human(total) + " · 本机剩余 " + StorageUsage.human(free), style = MaterialTheme.typography.bodyMedium)
    if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)

    for (r in list) {
        Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(r.label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Text(StorageUsage.human(r.bytes), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                }
                val frac = if (total > 0) (r.bytes.toFloat() / total).coerceIn(0.02f, 1f) else 0f
                Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(5.dp).clip(RoundedCornerShape(99.dp))
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))) {
                    Box(Modifier.fillMaxWidth(frac).height(5.dp).clip(RoundedCornerShape(99.dp)).background(MaterialTheme.colorScheme.primary))
                }
                if (r.hint.isNotEmpty()) Text(r.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                when (r.label) {
                    "撤回备份" -> {
                        FlowRow {
                            TextButton(onClick = { job { "已清理无效备份 " + StorageUsage.human(UndoLog.cleanOrphans(context)) } }) { Text("清理无效备份") }
                            TextButton(onClick = { job { "按上限清理了 " + StorageUsage.human(UndoLog.enforceNow(context)) } }) { Text("按上限清理") }
                            TextButton(onClick = { askUndoClear = true }) { Text("全部清空", color = MaterialTheme.colorScheme.error) }
                        }
                        var ucap by remember { mutableStateOf(UndoLog.limitMb(context)) }
                        Text("单次备份上限（自动：总量不超过 " + StorageUsage.human(UndoLog.autoCap(UndoLog.freeBytes(context) + r.bytes)) + "）", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FlowRow {
                            for ((v, label) in UndoLog.LIMIT_CHOICES) TextButton(onClick = {
                                UndoLog.setLimitMb(context, v); ucap = v
                                job { "上限已改为 $label，已清理 " + StorageUsage.human(UndoLog.enforceNow(context)) }
                            }) { Text((if (ucap == v) "● " else "") + label) }
                        }
                        V2Tasks(tick) { m -> msg = m; tick++ }
                    }
                    "回收站" -> {
                        TextButton(onClick = { showBin = true }) { Text("查看、恢复或清空") }
                        var rcap by remember { mutableStateOf(StorageUsage.recycleCapMb(context)) }
                        Text("占用上限", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FlowRow {
                            for ((v, label) in StorageUsage.RECYCLE_CHOICES) TextButton(onClick = {
                                StorageUsage.setRecycleCapMb(context, v); rcap = v
                                job { "上限已改为 $label，已清理 " + StorageUsage.human(StorageUsage.trimToCap(app.fds.tools.files.FsGuard.recycleDir(context), v * 1024 * 1024)) }
                            }) { Text((if (rcap == v) "● " else "") + label) }
                        }
                    }
                    "更新安装包" -> TextButton(onClick = { job { "已清理旧安装包 " + StorageUsage.human(StorageUsage.cleanOldApks(context)) } }) { Text("清理旧安装包") }
                    else -> {}
                }
            }
        }
    }
    if (askUndoClear) AlertDialog(
        onDismissRequest = { askUndoClear = false },
        title = { Text("清空全部撤回备份？") },
        text = { Text("清空后，AI 此前的改动将无法撤回。后续改动照常备份。") },
        confirmButton = { TextButton(onClick = {
            askUndoClear = false
            job { "已清空撤回备份 " + StorageUsage.human(UndoLog.clearAll(context)) }
        }) { Text("清空", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { askUndoClear = false }) { Text("取消") } }
    )
}


/** 1.9.167：撤回 V2 的任务列表——按任务看改了哪些文件，可以整个撤回，也可以只撤回一个文件。 */
@Composable
private fun V2Tasks(key: Int, onMsg: (String) -> Unit) {
    val context = LocalContext.current
    val tasks = remember(key) { try { app.fds.tools.device.PythonUndo.store(context).tasks().filter { !it.undone }.sortedByDescending { it.time }.take(10) } catch (e: Throwable) { emptyList() } }
    if (tasks.isEmpty()) return
    Text("近期任务（点击文件名仅撤回该文件）", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp))
    var open by remember(key) { mutableStateOf<String?>(null) }
    var confirm by remember(key) { mutableStateOf<Pair<String, String?>?>(null) }
    val fmt = remember { java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA) }
    for (t in tasks) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { open = if (open == t.id) null else t.id }, modifier = Modifier.weight(1f)) {
                Text(fmt.format(java.util.Date(t.time)) + (if (t.id.startsWith(UndoStore.UNDO)) " · 撤回前的样子，" else " · 改动 ") + t.changes.count { !it.back } + " 个文件", maxLines = 1)
            }
            TextButton(onClick = { confirm = t.id to null }) { Text("撤回全部") }
        }
        if (open == t.id) for (c in t.changes.filter { !it.back }) TextButton(onClick = { confirm = t.id to c.path }) {
            Text(File(c.path).name + (if (c.hash == null) "（新建）" else "（" + StorageUsage.human(c.size) + "）"),
                style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
    }
    confirm?.let { (id, path) ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(if (path == null) "撤回这个任务的全部改动？" else "仅撤回「" + File(path).name + "」？") },
            text = { Text("文件将恢复至任务开始前的状态，任务中新建的文件将被删除。如文件此后被您修改，将停止并提示。") },
            confirmButton = { TextButton(onClick = {
                confirm = null
                onMsg(try { app.fds.tools.device.PythonUndo.store(context).undo(id, path) } catch (e: Throwable) { "撤回失败：" + (e.message ?: "") })
            }) { Text("撤回") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } }
        )
    }
}
