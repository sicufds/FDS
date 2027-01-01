package app.fds.qqarchive

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PersistableBundle
import android.os.Process
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import app.fds.update.SensitiveConfirm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

internal object QqShareRules {
    const val MAX_FILES = 20
    private val mimePattern = Regex("[a-z0-9][a-z0-9!#$&^_.+-]*/[a-z0-9][a-z0-9!#$&^_.+-]*")
    private val unsafeName = Regex("[\\p{Cntrl}\\p{Cf}\\p{Zl}\\p{Zp}]")
    fun display(raw: String?) = raw.orEmpty().replace(unsafeName, " ").trim().take(256).ifBlank { "未命名文件" }
    fun mime(raw: String?): String = raw.orEmpty().trim().lowercase(Locale.ROOT)
        .takeIf { it.length <= 127 && mimePattern.matches(it) } ?: "application/octet-stream"

    data class Plan(val type: String, val count: Int, val caption: String) {
        val multiple get() = count > 1
        // Android expects one item per stream. Keep the note on the first attachment only.
        fun notes(): List<String> = if (caption.isEmpty()) emptyList()
            else List(count.coerceAtLeast(1)) { if (it == 0) caption else "" }
    }

    fun plan(types: List<String>, text: String): Plan? {
        if (types.size > MAX_FILES) return null
        val note = text.ifBlank { "" }
        if (note.isEmpty() && types.isEmpty() || note.isNotEmpty() && !Outgoing.safe(note)) return null
        val exact = types.map { mime(it) }.distinct()
        val family = exact.map { it.substringBefore('/') }.distinct().singleOrNull()
        val type = when {
            exact.isEmpty() -> "text/plain"
            exact.size == 1 -> exact.first()
            family in setOf("image", "video", "audio") -> "$family/*"
            else -> "*/*"
        }
        return Plan(type, types.size, note)
    }
}

private data class PickedFile(val uri: Uri, val name: String, val type: String, val bytes: Long?) {
    fun summary() = "$name · $type" + (bytes?.let { " · $it 字节" } ?: "")
}

// No broad storage permission, persistent grant, local copy or download.
private fun describeFile(c: Context, uri: Uri): PickedFile {
    require(uri.scheme == "content" && !uri.authority.isNullOrBlank() && uri.toString().length <= 4096)
    require(c.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        == PackageManager.PERMISSION_GRANTED)
    val resolver = c.contentResolver
    val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
    return requireNotNull(resolver.query(uri, columns, null, null, null)).use { cursor ->
        require(cursor.moveToFirst())
        val name = cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
        val size = cursor.getColumnIndex(OpenableColumns.SIZE)
        val bytes = if (size >= 0 && !cursor.isNull(size)) cursor.getLong(size).takeIf { it >= 0 } else null
        PickedFile(uri, QqShareRules.display(name), QqShareRules.mime(resolver.getType(uri)), bytes)
    }
}

private fun shareIntent(plan: QqShareRules.Plan, files: List<PickedFile>): Intent {
    require(plan.count == files.size)
    val intent = Intent(if (plan.multiple) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND)
        .setPackage("com.tencent.mobileqq").setType(plan.type)
    if (plan.caption.isNotEmpty()) {
        if (plan.multiple) intent.putCharSequenceArrayListExtra(Intent.EXTRA_TEXT, ArrayList<CharSequence>(plan.notes()))
        else intent.putExtra(Intent.EXTRA_TEXT, plan.caption)
    }
    if (files.isNotEmpty()) {
        val uris = ArrayList(files.map { it.uri })
        if (plan.multiple) intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        else intent.putExtra(Intent.EXTRA_STREAM, uris.first())
        val clip = ClipData("QQ", arrayOf(plan.type), ClipData.Item(plan.caption.ifEmpty { null }, null, null, uris.first()))
        for (uri in uris.drop(1)) clip.addItem(ClipData.Item(uri))
        intent.clipData = clip
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return intent
}

@Composable
internal fun PersonalShare(onClose: () -> Unit) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    val active = remember(c) { AtomicBoolean(true) }
    DisposableEffect(active) { onDispose { active.set(false) } }
    var files by remember { mutableStateOf(emptyList<PickedFile>()) }
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val plan = remember(files, note) { QqShareRules.plan(files.map { it.type }, note) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { result ->
        val merged = (files.map { it.uri } + result).distinct()
        if (merged.size > QqShareRules.MAX_FILES) {
            busy = false
            status = "每次最多选 ${QqShareRules.MAX_FILES} 个文件，已保留原选择"
        } else if (result.isEmpty()) {
            busy = false
        } else scope.launch {
            try {
                files = withContext(Dispatchers.IO) { merged.map { describeFile(c, it) } }
                status = ""
            } catch (_: Exception) {
                status = "部分附件无法读取，已保留原选择"
            } finally { busy = false }
        }
    }

    fun select(types: Array<String>) {
        if (busy) return
        busy = true
        try { picker.launch(types) } catch (_: Exception) {
            busy = false
            status = "文件选择器不可用"
        }
    }
    fun review() {
        val exact = plan ?: return
        if (busy) return
        val selected = files.toList()
        val detail = buildString {
            append("将以下内容交给 QQ。在 QQ 内核对登录账号和收件人，再由你确认发送。")
            if (selected.isNotEmpty()) append("\nQQ 将获得所选附件的临时读取权限。")
            selected.forEachIndexed { index, item -> append("\n${index + 1}. ${item.summary()}") }
            if (exact.caption.isNotEmpty()) append("\n\n${exact.caption}")
        }
        busy = true
        SensitiveConfirm.request(c, "确认分享内容", detail,
            action = {
                val valid = runCatching { active.get() && selected.all { describeFile(c, it.uri) == it } }.getOrDefault(false)
                if (valid) "可打开 QQ" else "附件已变化或权限失效，请重新选择"
            },
            onResult = { result ->
                busy = false
                if (active.get()) {
                    status = when {
                        result != "可打开 QQ" -> result
                        selected != files || exact != plan -> "内容已变更，请重新确认"
                        else -> try {
                            c.startActivity(shareIntent(exact, selected))
                            "已请求打开 QQ，无法确认发送结果。请核对后再决定是否重试。"
                        } catch (_: Exception) {
                            "QQ 未能接收此次分享，请检查安装状态或分批选择同类附件。草稿已保留。"
                        }
                    }
                }
            })
    }

    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("分享到个人 QQ") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("可只写文字，也可选图片、视频和文件，再附一句话。")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !busy, onClick = { select(arrayOf("image/*", "video/*")) }) { Text("照片或视频") }
                    OutlinedButton(enabled = !busy, onClick = { select(arrayOf("*/*")) }) { Text("选文件") }
                }
                files.forEachIndexed { i, file ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}. ${file.summary()}", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(enabled = !busy, onClick = { files = files - file; status = "" }) { Text("移除") }
                    }
                }
                OutlinedTextField(value = note, enabled = !busy, onValueChange = { note = it; status = "" },
                    label = { Text(if (files.isEmpty()) "消息" else "附言（选填）") },
                    maxLines = 6, modifier = Modifier.fillMaxWidth())
                if (plan == null && note.isNotBlank())
                    Text("请检查文字长度（最多 8192 字）、特殊字符或验证码等敏感内容。", color = MaterialTheme.colorScheme.error)
                if (files.isNotEmpty()) {
                    Text("QQ 可能忽略附言或不支持混合附件。请在 QQ 中核对预览，必要时可复制附言，或分开分享。",
                        style = MaterialTheme.typography.bodySmall)
                    if (note.isNotBlank()) TextButton(enabled = !busy && plan != null, onClick = {
                        status = try {
                            val clip = ClipData.newPlainText("QQ 附言", note)
                            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                            c.getSystemService(ClipboardManager::class.java)!!.setPrimaryClip(clip)
                            "已复制附言"
                        } catch (_: Exception) { "无法复制附言" }
                    }) { Text("复制附言") }
                }
                if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall)
                Text("草稿仅保留在本页，关闭后清空。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(enabled = !busy && plan != null, onClick = { review() }) { Text("核对并前往 QQ") } },
        dismissButton = { TextButton(enabled = !busy, onClick = onClose) { Text("关闭") } })
}
