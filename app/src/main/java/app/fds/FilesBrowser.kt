package app.fds

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 1.9.213：「AI 做的文件」改成文件管理器的样子：
 * 两个位置（我的文件 / 工作区）、按文件夹进出、排序、搜索、点一下出操作、长按多选批量删除。
 * 不再显示「上限 1 GB」，改成显示占用和手机剩余空间。开发用的仓库副本只统计、不列出。
 */
object FileBrowse {
    data class Item(val file: File, val dir: Boolean, val size: Long, val count: Int, val time: Long)

    /** 不给用户看的：开发仓库、隐藏和临时文件。 */
    fun hidden(f: File, root: File): Boolean =
        f.name.startsWith(".") || f.name.startsWith("_") || f.name == "__pycache__" || (f.parentFile == root && f.name == "repos")

    fun sizeOf(f: File): Pair<Long, Int> = try {
        if (f.isFile) f.length() to 1
        else { var s = 0L; var n = 0; f.walkTopDown().filter { it.isFile }.forEach { s += it.length(); n++ }; s to n }
    } catch (e: Exception) { 0L to 0 }

    fun list(dir: File, root: File, sort: String, query: String): List<Item> {
        val base: Sequence<File> = if (query.isBlank()) (dir.listFiles()?.asSequence() ?: emptySequence())
        else root.walkTopDown().onEnter { it == root || !hidden(it, root) }.filter { it.isFile && it.name.contains(query.trim(), true) }.take(500)
        val items = base.filter { !hidden(it, root) }.map {
            val (s, n) = sizeOf(it)
            Item(it, it.isDirectory, s, n, it.lastModified())
        }.toList()
        val folders = items.filter { it.dir }
        val files = items.filter { !it.dir }
        fun order(l: List<Item>) = when (sort) {
            "size" -> l.sortedByDescending { it.size }
            "name" -> l.sortedBy { it.file.name.lowercase() }
            else -> l.sortedByDescending { it.time }
        }
        return order(folders) + order(files)
    }

    fun human(b: Long): String = when {
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> "%.1f KB".format(b / 1024.0)
        b < 1024L * 1024 * 1024 -> "%.1f MB".format(b / 1024.0 / 1024.0)
        else -> "%.2f GB".format(b / 1024.0 / 1024.0 / 1024.0)
    }

    fun kind(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "png", "jpg", "jpeg", "webp", "gif" -> "🖼"
        "mp4", "mov", "mkv", "webm" -> "🎬"
        "mp3", "wav", "m4a", "ogg" -> "🎵"
        "zip", "7z", "rar", "gz", "tar" -> "📦"
        "apk" -> "📱"
        "py", "kt", "js", "ts", "java", "html", "css", "json", "xml" -> "🧾"
        "xlsx", "csv" -> "📊"
        "pdf", "docx", "pptx" -> "📄"
        else -> "📄"
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FilesBrowser() {
    val c = LocalContext.current
    val base = c.applicationContext.filesDir
    val roots = remember { listOf("我的文件" to File(base, "userfiles").also { it.mkdirs() }, "工作区" to File(base, "code_ws").also { it.mkdirs() }) }
    var which by remember { mutableStateOf(0) }
    val root = roots[which].second
    var dir by remember(which) { mutableStateOf(root) }
    var sort by remember { mutableStateOf("time") }
    var q by remember { mutableStateOf("") }
    var tick by remember { mutableStateOf(0) }
    var msg by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf<File?>(null) }
    val picked = remember { mutableStateListOf<File>() }
    var askBatch by remember { mutableStateOf(false) }
    val shown = 300
    // 换了筛选或排序，之前选的可能已经不在眼前：清掉，免得一起删
    LaunchedEffect(q, sort) { picked.clear() }
    val items = remember(dir, sort, q, tick) { FileBrowse.list(dir, root, sort, q) }
    // 空间概况：只报数，不设上限
    val usage = remember(tick) {
        val mine = FileBrowse.sizeOf(roots[0].second).first
        val ws = FileBrowse.sizeOf(roots[1].second).first
        val repos = FileBrowse.sizeOf(File(roots[1].second, "repos")).first
        val free = try { base.usableSpace } catch (e: Exception) { 0L }
        "我的文件 " + FileBrowse.human(mine) + " · 工作区 " + FileBrowse.human(ws - repos) +
            (if (repos > 0) " · 开发仓库 " + FileBrowse.human(repos) else "") + " · 本机剩余 " + FileBrowse.human(free)
    }

    PanelTitle("我的文件")
    Text(usage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
        roots.forEachIndexed { i, (name, _) -> FilterChip(which == i, { which = i; picked.clear(); q = "" }, label = { Text(name) }) }
    }
    OutlinedTextField(q, { q = it }, singleLine = true, placeholder = { Text("搜索文件名") },
        shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        val rel = dir.path.removePrefix(root.path).trim('/')
        if (dir != root && q.isBlank()) TextButton(onClick = { dir = dir.parentFile ?: root; picked.clear() }) { Text("‹ 上一级") }
        Text(roots[which].first + (if (rel.isEmpty() || q.isNotBlank()) "" else " / " + rel), style = MaterialTheme.typography.labelMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        for ((k, label) in listOf("time" to "时间", "size" to "大小", "name" to "名称"))
            Text(label, style = MaterialTheme.typography.labelMedium,
                color = if (sort == k) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).combinedClickable(onClick = { sort = k }).padding(horizontal = 9.dp, vertical = 14.dp))
    }
    if (picked.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.secondaryContainer).padding(horizontal = 8.dp)) {
        Text("已选择 " + picked.size + " 项", modifier = Modifier.weight(1f))
        TextButton(onClick = { picked.clear(); picked.addAll(items.take(shown).map { it.file }) }) { Text(if (items.size > shown) "全选已显示项" else "全选") }
        TextButton(onClick = { askBatch = true }) { Text("删除", color = MaterialTheme.colorScheme.error) }
        TextButton(onClick = { picked.clear() }) { Text("取消") }
    }
    if (items.isEmpty()) Text(if (q.isBlank()) "暂无文件。" else "未找到匹配的文件。", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
    val df = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    for (e in items.take(shown)) {
        val sel = e.file in picked
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(if (sel) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else androidx.compose.ui.graphics.Color.Transparent)
            .combinedClickable(
                onClick = {
                    when {
                        picked.isNotEmpty() -> if (sel) picked.remove(e.file) else picked.add(e.file)
                        e.dir -> { dir = e.file; q = "" }
                        else -> menu = e.file
                    }
                },
                onLongClick = { if (sel) picked.remove(e.file) else picked.add(e.file) })
            .padding(horizontal = 6.dp, vertical = 9.dp)) {
            Text(if (e.dir) "📁" else FileBrowse.kind(e.file.name), modifier = Modifier.width(30.dp))
            Column(Modifier.weight(1f)) {
                Text(e.file.name, style = MaterialTheme.typography.bodyMedium, fontWeight = if (e.dir) FontWeight.Medium else FontWeight.Normal,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text((if (e.dir) e.count.toString() + " 个文件 · " else "") + FileBrowse.human(e.size) + " · " + df.format(Date(e.time)) +
                    (if (q.isNotBlank()) " · " + (e.file.parentFile?.path?.removePrefix(root.path)?.trim('/')?.ifEmpty { "根目录" } ?: "") else ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (picked.isNotEmpty()) Checkbox(sel, { on -> if (on) picked.add(e.file) else picked.remove(e.file) })
        }
    }
    if (items.size > shown) Text("仅显示前 $shown 项，其余请搜索。", style = MaterialTheme.typography.bodySmall)
    if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    Text("点击文件查看操作，长按可多选。已删除的文件可在「设置 → 文件与备份 → 回收站」中恢复。", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(top = 6.dp))

    menu?.let { f ->
        var confirm by remember(f) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { menu = null }, title = { Text(f.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = { Column {
                Text(FileBrowse.human(f.length()) + " · " + df.format(Date(f.lastModified())), style = MaterialTheme.typography.bodySmall)
                if (!confirm) {
                    TextButton(onClick = { TaskOutputs.open(c, f)?.let { msg = it }; menu = null }) { Text("打开") }
                    TextButton(onClick = { TaskOutputs.share(c, f)?.let { msg = it }; menu = null }) { Text("分享") }
                    TextButton(onClick = { msg = TaskOutputs.saveToDownloads(c, f); menu = null }) { Text("保存到手机「下载」文件夹") }
                    TextButton(onClick = { confirm = true }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                } else Text("确认删除？文件将移至 FDS 回收站。")
            } },
            confirmButton = { if (confirm) TextButton(onClick = { msg = recycleOwnFile(c, f); menu = null; tick++ }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                else TextButton(onClick = { menu = null }) { Text("关闭") } },
            dismissButton = { if (confirm) TextButton(onClick = { confirm = false }) { Text("取消") } })
    }
    if (askBatch) AlertDialog(onDismissRequest = { askBatch = false }, title = { Text("删除选中的 " + picked.size + " 项？") },
        text = { Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            Text("文件将移至 FDS 回收站，不会立即清除。文件夹及其内容将一并移动。")
            Text(picked.joinToString("\n") { it.path.removePrefix(root.path).trim('/') + if (it.isDirectory) "/" else "" }, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        } },
        confirmButton = { TextButton(onClick = {
            val res = picked.toList().map { recycleOwnFile(c, it) }
            val bad = res.count { it.startsWith("删除失败") }
            msg = "已移到回收站 " + (res.size - bad) + " 项" + (if (bad > 0) "，" + bad + " 项删除失败" else "")
            picked.clear(); askBatch = false; tick++
        }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { askBatch = false }) { Text("取消") } })
}
