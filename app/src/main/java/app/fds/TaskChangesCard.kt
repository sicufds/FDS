package app.fds

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File

/** 这次对话里 AI 改了哪些文件。纯逻辑，方便测试。 */
object TaskChanges {
    /** by：正在看的这个智能体。别的智能体、插件和外部 AI 改的都不算它的。 */
    fun inWindow(tasks: List<UndoStore.Task>, fromMs: Long, toMs: Long, by: String): List<UndoStore.Task> =
        tasks.filter { !it.undone && !it.remote && it.by == by && it.time in fromMs..toMs && it.changes.isNotEmpty() }
    fun summary(ts: List<UndoStore.Task>): String {
        val files = ts.flatMap { it.changes }.map { it.path }.distinct()
        val bytes = ts.flatMap { it.changes }.sumOf { it.size }
        return "本次改动 " + files.size + " 个文件 · 备份 " + StorageUsage.human(bytes)
    }
}

/** 1.9.190：任务做完在回答下面带一张小卡：改了哪些文件、备份多大，能直接撤回。 */
@Composable
fun TaskChangesCard(fromMs: Long, toMs: Long, by: String) {
    val ctx = LocalContext.current
    var key by remember { mutableStateOf(0) }
    val ts = remember(fromMs, toMs, by, key) { try {
        TaskChanges.inWindow(app.fds.tools.device.PythonUndo.store(ctx).tasks(), fromMs, toMs, by) } catch (e: Throwable) { emptyList() } }
    if (ts.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        SkinLine()
        Column(Modifier.padding(top = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(12.dp).background(androidx.compose.ui.graphics.Color(LocalSkin.current.primary)))
                Text(TaskChanges.summary(ts) + (if (open) " ▴" else " ›"), style = Type.bodyStrong,
                    modifier = Modifier.weight(1f).clickable { open = !open }.padding(vertical = 6.dp))
                SmallAction("撤回") { ask = true }
            }
            if (open) for (c in ts.flatMap { it.changes }.distinctBy { it.path })
                Text(File(c.path).name + (if (c.hash == null) "（新建）" else ""), style = MaterialTheme.typography.bodySmall, maxLines = 1)
            if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text("撤回本次的全部改动？") },
        text = { Text("文件将恢复至任务开始前的状态，新建的文件将被删除。如文件此后被您修改，将停止并提示。") },
        confirmButton = { TextButton(onClick = {
            ask = false
            val st = try { app.fds.tools.device.PythonUndo.store(ctx) } catch (e: Throwable) { null }
            msg = if (st == null) "备份功能未开启" else ts.joinToString("；") { t -> try { st.undo(t.id, null) } catch (e: Throwable) { "撤回失败：" + (e.message ?: "") } }
            key++
        }) { Text("撤回") } },
        dismissButton = { TextButton(onClick = { ask = false }) { Text("取消") } })
}
