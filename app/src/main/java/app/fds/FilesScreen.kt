package app.fds

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.fds.tools.files.FileOps
import app.fds.tools.files.FsGuard
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class Ask { NONE, MKDIR, NEWTEXT, RENAME }

/**
 * 文件页：浏览、搜索、重命名、复制/移动、压缩、编辑文本、分享、删除（进回收站）。
 * 这里每一步都是用户自己点的，所以不再弹确认；删除仍然只是进回收站。
 * [onAsk] 把一句话交给主 AI（让它帮忙找、整理）。
 */
@Composable
fun FilesScreen(canAsk: Boolean, onAsk: (String) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val root = remember { FsGuard.root() }
    var permOk by remember { mutableStateOf(FsGuard.hasAllFilesPermission()) }
    var cwd by remember { mutableStateOf(root) }
    var tick by remember { mutableStateOf(0) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<File>?>(null) }
    var msg by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<File?>(null) }
    var clip by remember { mutableStateOf<File?>(null) }
    var clipMove by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf(Ask.NONE) }
    var askText by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<File?>(null) }
    var editText by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf<File?>(null) }
    var showRecycle by remember { mutableStateOf(false) }
    var aiText by remember { mutableStateOf("") }

    fun goUp() {
        if (results != null) { results = null; return }
        if (cwd.path != root.path) cwd = cwd.parentFile ?: root else onBack()
    }
    fun run(block: () -> String) {
        try { msg = block() } catch (e: Exception) { msg = "操作失败：" + (e.message ?: "未知原因") }
        tick++
    }
    fun uriOf(f: File): Uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", f)
    fun mimeOf(f: File): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"

    BackHandler { if (editing != null) editing = null else goUp() }

    if (editing != null) {
        val f = editing!!
        Column(Modifier.fillMaxSize().systemBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("编辑：" + f.name, style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(editText, { editText = it }, modifier = Modifier.fillMaxWidth().weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    run { FileOps.saveText(context, f, editText); editing = null; "已保存（旧版本在回收站中）" }
                }) { Text("保存") }
                TextButton(onClick = { editing = null }) { Text("取消") }
            }
        }
        return
    }

    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { goUp() }) { Text("← 返回") }
            TextButton(onClick = { showRecycle = true }) { Text("🗑 回收站") }
        }
        if (!permOk) {
            Text("文件页需要「所有文件访问」权限，才能浏览和管理手机存储。", style = MaterialTheme.typography.bodyMedium)
            Button(onClick = {
                try {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + context.packageName)))
                } catch (e: Exception) {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }) { Text("前往授权") }
            TextButton(onClick = { permOk = FsGuard.hasAllFilesPermission() }) { Text("我已授权，刷新") }
            return@Column
        }

        val rel = cwd.path.removePrefix(root.path).ifEmpty { "/" }
        Text("📁 $rel", style = MaterialTheme.typography.titleSmall)
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            TextButton(onClick = { ask = Ask.MKDIR; askText = "" }) { Text("新建文件夹") }
            TextButton(onClick = { ask = Ask.NEWTEXT; askText = "新建文本.txt" }) { Text("新建文本") }
            if (clip != null) {
                TextButton(onClick = {
                    val c = clip!!
                    run { val d = FileOps.paste(c, cwd, clipMove); if (clipMove) clip = null; "已粘贴至：" + d.name }
                }) { Text("粘贴(" + clip!!.name.take(8) + ")") }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(query, { query = it }, modifier = Modifier.weight(1f), singleLine = true, placeholder = { Text("在当前文件夹中搜索名称") })
            Button(onClick = {
                val q = query.trim().lowercase()
                if (q.isEmpty()) { results = null } else {
                    results = cwd.walkTopDown().onEnter { !(it.path == root.path + "/Android") }
                        .filter { it != cwd && it.name.lowercase().contains(q) }.take(200).toList()
                    msg = "找到 " + results!!.size + " 项（最多显示 200）"
                }
            }) { Text("搜索") }
        }
        if (canAsk) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(aiText, { aiText = it }, modifier = Modifier.weight(1f), singleLine = true, placeholder = { Text("输入整理要求，例如：整理此处的截图") })
                TextButton(onClick = {
                    if (aiText.isNotBlank()) { onAsk("在手机文件夹「$rel」里：" + aiText.trim()); aiText = "" }
                }) { Text("提交给 AI") }
            }
        }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)

        val list = remember(cwd, tick, results) { results ?: FileOps.list(cwd) }
        if (list.isEmpty()) Text("（空）", style = MaterialTheme.typography.bodyMedium)
        LazyColumn(Modifier.fillMaxWidth()) {
            items(list) { f ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        if (f.isDirectory) { results = null; cwd = f } else picked = f
                    }.padding(vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(if (f.isDirectory) "📁" else "📄")
                    Column(Modifier.weight(1f)) {
                        Text(f.name, style = MaterialTheme.typography.bodyLarge)
                        val info = (if (f.isDirectory) "文件夹" else FileOps.sizeText(f.length())) + " · " +
                            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(f.lastModified()))
                        Text(info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (f.isDirectory) TextButton(onClick = { picked = f }) { Text("⋯") }
                }
            }
        }
    }

    // 单个文件/文件夹的操作菜单
    picked?.let { f ->
        AlertDialog(
            onDismissRequest = { picked = null },
            confirmButton = { TextButton(onClick = { picked = null }) { Text("关闭") } },
            title = { Text(f.name) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (f.isFile) {
                        TextButton(onClick = {
                            picked = null
                            run {
                                val i = Intent(Intent.ACTION_VIEW).setDataAndType(uriOf(f), mimeOf(f))
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(i); "已打开"
                            }
                        }) { Text("打开") }
                        TextButton(onClick = {
                            picked = null
                            run {
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = mimeOf(f); putExtra(Intent.EXTRA_STREAM, uriOf(f))
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(send, "分享").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "请在分享面板中选择发送对象"
                            }
                        }) { Text("分享给他人") }
                        if (FileOps.isTextFile(f)) TextButton(onClick = {
                            picked = null
                            run { editText = FileOps.readText(f); editing = f; "" }
                        }) { Text("编辑文本") }
                    }
                    TextButton(onClick = { renameTarget = f; picked = null; ask = Ask.RENAME; askText = f.name }) { Text("重命名") }
                    TextButton(onClick = { clip = f; clipMove = false; picked = null; msg = "已复制，请在目标文件夹点击「粘贴」" }) { Text("复制") }
                    TextButton(onClick = { clip = f; clipMove = true; picked = null; msg = "已剪切，请在目标文件夹点击「粘贴」" }) { Text("移动") }
                    TextButton(onClick = {
                        picked = null
                        msg = "正在压缩…"
                        Thread {
                            val m = try { "已压缩：" + FileOps.zip(f).name } catch (e: Exception) { "操作失败：" + (e.message ?: "") }
                            android.os.Handler(android.os.Looper.getMainLooper()).post { msg = m; tick++ }
                        }.start()
                    }) { Text("压缩为 zip") }
                    TextButton(onClick = { val x = f; picked = null; confirmDelete = x }) { Text("删除（进回收站）") }
                }
            }
        )
    }

    confirmDelete?.let { f ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("删除「" + f.name + "」？") },
            text = { Text("文件将移至回收站，30 天内可恢复。") },
            confirmButton = { TextButton(onClick = { confirmDelete = null; run { FileOps.delete(context, f); "已移至回收站" } }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } }
        )
    }

    if (ask != Ask.NONE) {
        AlertDialog(
            properties = TypedDialog,
            onDismissRequest = { ask = Ask.NONE },
            title = { Text(when (ask) { Ask.MKDIR -> "新建文件夹"; Ask.NEWTEXT -> "新建文本文件"; else -> "重命名" }) },
            text = { OutlinedTextField(askText, { askText = it }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    val a = ask; val t = askText; ask = Ask.NONE
                    run {
                        when (a) {
                            Ask.MKDIR -> { FileOps.mkdir(cwd, t); "已新建" }
                            Ask.NEWTEXT -> { FileOps.newText(cwd, t); "已新建" }
                            else -> { FileOps.rename(renameTarget!!, t); "已重命名" }
                        }
                    }
                }) { Text("确定") }
            },
            dismissButton = { TextButton(onClick = { ask = Ask.NONE }) { Text("取消") } }
        )
    }

    if (showRecycle) {
        val dir = FsGuard.recycleDir(context)
        val bin = remember(showRecycle, tick) { dir.listFiles()?.sortedByDescending { it.name } ?: emptyList() }
        AlertDialog(
            onDismissRequest = { showRecycle = false },
            title = { Text("回收站（" + bin.size + "）") },
            text = {
                LazyColumn {
                    items(bin) { item ->
                        val shownName = item.name.substringAfter("__").replace('｜', '/')
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(shownName, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = {
                                run {
                                    val target = File(root, shownName)
                                    if (target.exists()) throw IllegalStateException("原位置已有同名文件")
                                    target.parentFile?.mkdirs()
                                    item.copyRecursively(target, overwrite = false); item.deleteRecursively(); "已恢复：$shownName"
                                }
                            }) { Text("恢复") }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showRecycle = false }) { Text("关闭") } },
            dismissButton = { TextButton(onClick = { dir.listFiles()?.forEach { it.deleteRecursively() }; tick++ }) { Text("清空") } }
        )
    }
}

private var renameTarget: File? = null
