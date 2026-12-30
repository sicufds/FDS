package app.fds

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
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
import app.fds.account.AppLock
import app.fds.account.Backup
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 安全与备份：应用锁 + 备份迁移（换手机用）。 */
@Composable
fun AccountScreen(core: FdsCore, onBack: () -> Unit) {
    val context = LocalContext.current
    val ui = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    var lockOn by remember { mutableStateOf(AppLock.isOn(context)) }
    var msg by remember { mutableStateOf("") }
    var includeKeys by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<ByteArray?>(null) }
    var importBytes by remember { mutableStateOf<ByteArray?>(null) }
    var importCode by remember { mutableStateOf("") }
    var importName by remember { mutableStateOf("") }
    var skipped by remember { mutableStateOf<List<String>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var codeConfirmed by remember { mutableStateOf(false) }
    var keyWarn by remember { mutableStateOf(false) }
    var cloudWarn by remember { mutableStateOf(false) }

    // 本地存储的文档提供者；其他的（网盘等）可能会同步到云端
    fun looksCloud(uri: Uri): Boolean = uri.authority !in listOf(
        "com.android.externalstorage.documents", "com.android.providers.downloads.documents", "com.android.providers.media.documents"
    )

    fun sizeOf(uri: Uri): Long = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L
        } ?: -1L
    } catch (e: Exception) {
        -1L
    }

    fun nameOf(uri: Uri): String = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null
        }
    } catch (e: Exception) { null } ?: "未命名文件"

    // 恢复或保存进行中，不让返回
    BackHandler(enabled = busy || (code.isNotEmpty() && !codeConfirmed)) { msg = "正在处理，请稍候" }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val bytes = pending
        if (uri != null && bytes != null) {
            busy = true
            Thread {
                val ok = try {
                    context.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
                    true
                } catch (e: Exception) {
                    false
                }
                ui.post {
                    busy = false
                    pending = null
                    code = ""
                    codeConfirmed = false
                    msg = if (ok) "备份文件已保存" + (if (skipped.isEmpty()) "" else "（部分备份，" + skipped.size + " 个大文件未包含）") + "。恢复码不再显示；如遗失，请重新导出备份。" else "保存失败，请更换保存位置"
                    if (ok && looksCloud(uri)) cloudWarn = true
                }
            }.start()
        } else {
            msg = "已取消保存"
            code = ""
            codeConfirmed = false
            pending = null
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        // 换选就先放下上一份：以前新选的读取失败时，「恢复」用的仍是上一份
        if (uri != null) { importBytes = null; importCode = ""; importName = "" }
        val declared = if (uri != null) sizeOf(uri) else -1L
        if (uri != null && declared > Backup.MAX_BYTES) {
            msg = "文件超过 100 MB，不是有效的 FDS 备份"
        } else if (uri != null) {
            busy = true
            Thread {
                val name = nameOf(uri)
                // 即使系统没报告大小，也最多读 100MB，超了就停
                val bytes = try {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(65536)
                        var total = 0L
                        var tooBig = false
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > Backup.MAX_BYTES) { tooBig = true; break }
                            out.write(buf, 0, n)
                        }
                        if (tooBig) null else out.toByteArray()
                    }
                } catch (e: Exception) {
                    null
                }
                ui.post {
                    busy = false
                    if (bytes == null) {
                        msg = "读取失败，或文件超过 100 MB"
                    } else {
                        importBytes = bytes
                        importName = name
                        msg = "已选择备份文件，请输入恢复码"
                    }
                }
            }.start()
        }
    }

    Column(
        modifier = Modifier
            .systemBarsPadding()
            .padding(24.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SkinHead("账号、安全与备份", onBack = { if (busy || (code.isNotEmpty() && !codeConfirmed)) msg = "正在处理，请稍候" else onBack() })

        CloudAccountCard()

        StorageCard()
        BridgeCard()

        Text("应用锁", style = MaterialTheme.typography.titleMedium)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("打开 FDS 时验证指纹、面容或锁屏密码", modifier = Modifier.weight(1f))
            Switch(checked = lockOn, onCheckedChange = { want ->
                if (!want) {
                    AppLock.prompt(context, "关闭应用锁", {
                        AppLock.setOn(context, false)
                        lockOn = false
                    }, { msg = it })
                } else if (!AppLock.available(context)) {
                    msg = "本机未设置指纹、面容或锁屏密码，请先在系统设置中完成设置。\n" + AppLock.diagnose(context)
                } else {
                    AppLock.prompt(context, "开启应用锁", {
                        AppLock.setOn(context, true)
                        lockOn = true
                    }, { msg = it })
                }
            })
        }
        Text(
            "FDS 使用手机的解锁方式，不单独保存口令。如忘记锁屏密码，请按手机厂商提供的方式找回。" +
                "离开 FDS 超过 30 秒后需重新验证。悬浮球中正在执行的任务不受影响。",
            style = MaterialTheme.typography.bodySmall
        )

        Text("备份与迁移", style = MaterialTheme.typography.titleMedium)
        Text(
            "备份内容：记忆、角色设置与图片、我的工具、我的文件、常规设置。不含：超过 20 MB 的单个文件（导出时列出）、权限开关（新设备需重新授权）、本地模型文件（需重新导入）、对话历史。",
            style = MaterialTheme.typography.bodySmall
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("同时备份 API Key（加密保存，默认不含）", modifier = Modifier.weight(1f))
            Switch(checked = includeKeys, onCheckedChange = { if (it) keyWarn = true else includeKeys = false })
        }
        Button(enabled = !busy, onClick = {
            busy = true
            msg = "正在打包并加密…"
            Thread {
                val c = Backup.newCode()
                val left = ArrayList<String>()
                val bytes = try { Backup.export(context, core, includeKeys, c, left) } catch (e: Throwable) { null }
                ui.post {
                    busy = false
                    skipped = left
                    if (bytes == null) {
                        msg = "打包失败"
                    } else if (bytes.size > Backup.MAX_BYTES) {
                        msg = "备份超过 100 MB，请先清理「我的文件」或「我的工具」"
                    } else {
                        code = c
                        codeConfirmed = false
                        pending = bytes
                    }
                }
            }.start()
        }) { Text("导出备份") }
        Text("从备份恢复", style = MaterialTheme.typography.titleSmall)
        Button(enabled = !busy, onClick = { picker.launch(arrayOf("*/*")) }) { Text("选择备份文件") }
        if (importBytes != null) {
            Text("当前文件：$importName", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(
                modifier = Modifier.fillMaxWidth(),
                value = importCode,
                onValueChange = { importCode = it },
                label = { Text("恢复码（如 ABCD-EFGH-JKLM-NPQR-STUV）") }
            )
            Button(enabled = !busy && importCode.isNotBlank(), onClick = {
                val bytes = importBytes ?: return@Button
                busy = true
                msg = "正在恢复…"
                Thread {
                    val r = try {
                        Backup.import(context, core, bytes, importCode)
                    } catch (e: Throwable) {
                        Backup.Result(false, "恢复失败，操作已终止。可更换备份文件后重试。")
                    }
                    ui.post {
                        busy = false
                        msg = r.message
                        if (r.ok) {
                            importBytes = null
                            importCode = ""
                        }
                    }
                }.start()
            }) { Text("恢复") }
        }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall)
    }

    if (code.isNotEmpty() && !codeConfirmed) {
        AlertDialog(
            onDismissRequest = { },
            title = { Text("请抄录恢复码") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (skipped.isNotEmpty()) Text("以下 " + skipped.size + " 个文件超过 20 MB，不包含在本次备份中，请另行保存：\n" +
                        skipped.take(10).joinToString("\n") + (if (skipped.size > 10) "\n等 " + skipped.size + " 个" else ""),
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    Text(code, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "请用纸笔抄录。请勿截图、复制或发送给他人，剪贴板和输入法内容可能被其他应用读取。" +
                            "抄录完成后点击「继续」，此后恢复码不再显示。",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    codeConfirmed = true
                    saver.launch("fds-backup-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.getDefault()).format(Date()) + ".fdsbak")
                }) { Text("已抄录，选择保存位置") }
            },
            dismissButton = {
                TextButton(onClick = {
                    code = ""
                    pending = null
                    msg = "已取消导出"
                }) { Text("取消导出") }
            }
        )
    }
    if (keyWarn) {
        AlertDialog(
            onDismissRequest = { keyWarn = false },
            title = { Text("将 API Key 纳入备份？") },
            text = { Text("API Key 将随备份加密保存。备份文件与恢复码同时泄露时，他人可使用您的 Key 并产生费用。") },
            confirmButton = { TextButton(onClick = { includeKeys = true; keyWarn = false }) { Text("确认包含") } },
            dismissButton = { TextButton(onClick = { keyWarn = false }) { Text("不包含") } }
        )
    }
    if (cloudWarn) {
        AlertDialog(
            onDismissRequest = { cloudWarn = false },
            title = { Text("该位置可能同步至云端") },
            text = { Text("所选位置可能是网盘或云端目录。备份文件可存放于此，但请勿将恢复码存放在同一位置。") },
            confirmButton = { TextButton(onClick = { cloudWarn = false }) { Text("确定") } }
        )
    }
}
