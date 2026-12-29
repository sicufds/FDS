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
    fun add(more: List<File>) { files = (files + more).distinctBy { it.path }.take(10) }
    /** 发出去的话：文字加上附件名。 */
    fun with(text: String): String = text.trim().ifEmpty { "请查看这些文件" } + ChatView.attachNote(files.map { it.name })
}

@Composable
internal fun AttachChips(a: Attachments) {
    if (a.files.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (f in a.files) AssistChip(onClick = { a.files = a.files - f }, label = { Text("📎 " + f.name.substringAfter('_').take(24) + "  ×") })
    }
}

/** 点「+」出来的菜单：照片、文件、收集箱。 */
@Composable
internal fun AttachMenu(a: Attachments, open: Boolean, onClose: () -> Unit) {
    val c = LocalContext.current; var fromInbox by remember { mutableStateOf(false) }
    fun keep(uris: List<Uri>, unit: String, name: (Int) -> String) {
        val got = uris.mapIndexedNotNull { i, u -> try { c.contentResolver.openInputStream(u)?.use { Inbox.add(c, nameOf(c, u) ?: name(i), it) } } catch (e: Exception) { null } }
        if (got.size < uris.size) done(c, "${uris.size - got.size} $unit 过大或无法读取")
        a.add(got)
    }
    // 系统照片选择器，不用给相册权限
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { u: List<Uri> -> keep(u, "张") { "photo_${System.currentTimeMillis() % 100000}_$it.jpg" } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { u: List<Uri> -> keep(u, "个文件") { "file" } }
    DropdownMenu(expanded = open, onDismissRequest = onClose) {
        DropdownMenuItem(text = { Text("从相册选照片") }, onClick = { onClose(); gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) })
        DropdownMenuItem(text = { Text("选择手机文件") }, onClick = { onClose(); picker.launch(arrayOf("*/*")) })
        DropdownMenuItem(text = { Text("从收集箱选择") }, onClick = { onClose(); fromInbox = true })
    }
    if (fromInbox) {
        val files = remember { try { Inbox.list(c).sortedByDescending { it.lastModified() } } catch (e: Exception) { emptyList() } }
        var chosen by remember { mutableStateOf(a.files.map { it.path }.toSet()) }
        AlertDialog(onDismissRequest = { fromInbox = false }, title = { Text("从收集箱选择") },
            text = { LazyColumn(Modifier.fillMaxWidth().height(360.dp)) {
                if (files.isEmpty()) item { Text("收集箱为空。可在其他应用中点击「分享 → 放进 FDS 收集箱」，或使用「选择手机文件」。", style = Type.small) }
                items(files) { f -> Row(Modifier.fillMaxWidth().clickable { chosen = if (f.path in chosen) chosen - f.path else chosen + f.path }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = f.path in chosen, onCheckedChange = { chosen = if (it) chosen + f.path else chosen - f.path })
                    Text(f.name.substringAfter('_').take(36), style = Type.body)
                } }
            } },
            confirmButton = { TextButton(onClick = { a.files = files.filter { it.path in chosen }.take(10); fromInbox = false }) { Text("添加") } },
            dismissButton = { TextButton(onClick = { fromInbox = false }) { Text("取消") } })
    }
}

private fun nameOf(c: Context, u: Uri): String? = try {
    c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
} catch (e: Exception) { null }
