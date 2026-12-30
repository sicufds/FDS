package app.fds

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.unit.dp
import app.fds.tools.files.Inbox
import java.io.File

/** 这句话要带上的文件。选好的先放进收集箱，AI 从那里读。对话页和行动页共用。 */
internal class Attachments {
    var files by mutableStateOf(listOf<File>())
    /** 没加上的要写明是哪几个，不悄悄丢掉。 */
    var note by mutableStateOf("")
    /** 正在复制时显示的进度；空 = 没有在复制。 */
    var busy by mutableStateOf(""); private set
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var stopped = false; @Volatile private var open: java.io.InputStream? = null

    private fun names(l: List<String>) = l.take(3).joinToString("、") { "「$it」" } + if (l.size > 3) " 等 ${l.size} 个文件" else ""
    fun add(more: List<File>, failed: List<String> = emptyList()) { val (now, over) = fit(files, more); files = now
        note = listOfNotNull(if (failed.isEmpty()) null else names(failed) + "过大或无法读取，未添加", if (over.isEmpty()) null else "每次最多附加 $MAX 个文件，" + names(over.map { it.name.substringAfter('_') }) + "未添加").joinToString("；") }

    /** 在后台逐个复制，云盘文件可能很慢；随时能取消，已经复制好的保留。 */
    fun bring(c: Context, uris: List<Uri>, name: (Int) -> String) { if (busy.isNotEmpty() || uris.isEmpty()) return
        val app = c.applicationContext; stopped = false; note = ""; busy = "正在添加第 1 个，共 ${uris.size} 个"
        Thread({ val got = ArrayList<File>(); val bad = ArrayList<String>(); var skipped = 0
            for ((i, u) in uris.withIndex()) { if (stopped) { skipped = uris.size - i; break }
                val title = nameOf(app, u) ?: name(i)
                fun say(b: Long) = ui.post { busy = "正在添加第 ${i + 1} 个，共 ${uris.size} 个" + if (b >= 1 shl 20) "（已复制 ${b shr 20} MB）" else "" }
                say(0)
                val f = try { app.contentResolver.openInputStream(u)?.use { s -> open = s; Inbox.add(app, title, Counting(s) { b -> if (stopped) throw java.io.IOException("已取消"); say(b) }) } } catch (_: Exception) { null } finally { open = null }
                if (f != null) got.add(f) else if (stopped) { skipped = uris.size - i; break } else bad.add(title) }
            ui.post { busy = ""; add(got, bad); if (skipped > 0) note = listOf("已取消，$skipped 个文件未添加", note).filter { it.isNotEmpty() }.joinToString("；") }
        }, "fds-attach").start() }
    fun cancel() { stopped = true; val s = open; Thread { try { s?.close() } catch (_: Exception) { } }.start() }

    /** 每读过 1 MB 报一次。 */
    private class Counting(s: java.io.InputStream, val on: (Long) -> Unit) : java.io.FilterInputStream(s) { private var n = 0L; private var last = 0L
        override fun read(b: ByteArray, off: Int, len: Int): Int { if (n - last >= 1 shl 20 || n == 0L) { last = n; on(n) }; return super.read(b, off, len).also { if (it > 0) n += it } } }

    companion object { const val MAX = 10
        /** 放得下的和放不下的。已经选好的优先。 */
        fun fit(now: List<File>, more: List<File>): Pair<List<File>, List<File>> { val all = (now + more).distinctBy { it.path }; return all.take(MAX) to all.drop(MAX) } }
    /** 发出去的话：文字加上附件名。 */
    fun with(text: String): String = text.trim().ifEmpty { if (ChatView.onlyPictures(files.map { it.name })) ChatView.PICTURES else "请查看这些文件" } + ChatView.attachNote(files.map { it.name })
}

@Composable
internal fun AttachChips(a: Attachments) {
    if (a.busy.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { Text(a.busy, Modifier.weight(1f, fill = false), style = Type.small); TextButton(onClick = { a.cancel() }) { Text("取消") } }
    if (a.note.isNotEmpty()) Text(a.note, style = Type.small, color = androidx.compose.ui.graphics.Color(LocalSkin.current.blocked))
    if (a.files.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (f in a.files) AssistChip(onClick = { a.files = a.files - f }, label = { Text("📎 " + f.name.substringAfter('_').take(24) + "  ×") })
    }
}

/** 点「+」出来的菜单：照片、文件、收集箱。 */
@Composable
internal fun AttachMenu(a: Attachments, open: Boolean, onClose: () -> Unit) {
    val c = LocalContext.current; var fromInbox by remember { mutableStateOf(false) }
    // 系统照片选择器，不用给相册权限
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { u: List<Uri> -> a.bring(c, u) { "photo_${System.currentTimeMillis() % 100000}_$it.jpg" } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { u: List<Uri> -> a.bring(c, u) { "file" } }
    DropdownMenu(expanded = open, onDismissRequest = onClose) {
        DropdownMenuItem(text = { Text("从相册选照片") }, onClick = { onClose(); gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) })
        DropdownMenuItem(text = { Text("选择手机文件") }, onClick = { onClose(); picker.launch(arrayOf("*/*")) })
        DropdownMenuItem(text = { Text("从收集箱选择") }, onClick = { onClose(); fromInbox = true })
    }
    if (fromInbox) {
        val files = remember { try { Inbox.list(c).sortedByDescending { it.lastModified() } } catch (e: Exception) { emptyList() } }
        var chosen by remember { mutableStateOf(a.files.map { it.path }.toSet()) }
        AlertDialog(onDismissRequest = { fromInbox = false }, title = { Text("从收集箱选择（${chosen.size}/${Attachments.MAX}）") },
            text = { LazyColumn(Modifier.fillMaxWidth().height(360.dp)) {
                if (files.isEmpty()) item { Text("收集箱为空。可在其他应用中点击「分享 → 放进 FDS 收集箱」，或使用「选择手机文件」。", style = Type.small) }
                items(files) { f -> Row(Modifier.fillMaxWidth().clickable { chosen = if (f.path in chosen) chosen - f.path else chosen + f.path }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = f.path in chosen, onCheckedChange = { chosen = if (it) chosen + f.path else chosen - f.path })
                    Text(f.name.substringAfter('_').take(36), style = Type.body)
                } }
            } },
            confirmButton = { TextButton(onClick = { a.files = emptyList(); a.add(files.filter { it.path in chosen }); fromInbox = false }) { Text("添加") } },
            dismissButton = { TextButton(onClick = { fromInbox = false }) { Text("取消") } })
    }
}

private fun nameOf(c: Context, u: Uri): String? = try {
    c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
} catch (e: Exception) { null }
