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

    // 恢复或保存进行中，不让返回
    BackHandler(enabled = busy || (code.isNotEmpty() && !codeConfirmed)) { msg = "正在处理，请稍等" }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val bytes = pending
        if (uri != null && bytes != null) {
            busy = true
            Thread {
                val ok = try {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    true
                } catch (e: Exception) {
                    false
                }
                ui.post {
                    busy = false
                    pending = null
                    code = ""
                    codeConfirmed = false
                    msg = if (ok) "备份文件已保存。恢复码不会再显示；丢了的话，重新导出一份就行。" else "保存失败，请换个位置再试"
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
        val declared = if (uri != null) sizeOf(uri) else -1L
        if (uri != null && declared > Backup.MAX_BYTES) {
            msg = "文件太大（超过 100MB），不是 FDS 的备份，换一个"
        } else if (uri != null) {
            busy = true
            Thread {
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
                        msg = "读取失败，或文件太大（超过 100MB）"
                    } else {
                        importBytes = bytes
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
        Text("账号、安全与备份", style = MaterialTheme.typography.headlineSmall)
        Button(onClick = { if (busy || (code.isNotEmpty() && !codeConfirmed)) msg = "正在处理，请稍等" else onBack() }) { Text("返回") }

        CloudAccountCard()

        StorageCard()
        BridgeCard()

        Text("应用锁", style = MaterialTheme.typography.titleMedium)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("打开 FDS 需要验证（指纹、面容或手机锁屏密码）", modifier = Modifier.weight(1f))
            Switch(checked = lockOn, onCheckedChange = { want ->
                if (!want) {
                    AppLock.prompt(context, "关闭应用锁", {
                        AppLock.setOn(context, false)
                        lockOn = false
                    }, { msg = it })
                } else if (!AppLock.available(context)) {
                    msg = "这台手机还没有设置指纹、面容或锁屏密码，请先到系统设置里设置一个。\n" + AppLock.diagnose(context)
                } else {
                    AppLock.prompt(context, "开启应用锁", {
                        AppLock.setOn(context, true)
                        lockOn = true
                    }, { msg = it })
                }
            })
        }
        Text(
            "FDS 自己不保存口令，用的是手机的解锁方式，所以没有“FDS 口令忘记了”这回事；手机锁屏密码忘了，要按手机官方方式找回。" +
                "离开 FDS 超过 30 秒再回来会重新验证。悬浮球上正在执行的任务不受影响。",
            style = MaterialTheme.typography.bodySmall
        )

        Text("备份与换手机", style = MaterialTheme.typography.titleMedium)
        Text(
            "会备份：记忆、角色设置、角色图片、我的工具、我的文件、常规设置。不会带走：权限类开关（新手机要重新授权）、本地模型文件（太大，重新导入）、对话历史。",
            style = MaterialTheme.typography.bodySmall
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("同时备份 API Key（加密保存，默认不含）", modifier = Modifier.weight(1f))
            Switch(checked = includeKeys, onCheckedChange = { if (it) keyWarn = true else includeKeys = false })
        }
        Button(enabled = !busy, onClick = {
            busy = true
            msg = "正在打包加密…"
            Thread {
                val c = Backup.newCode()
                val bytes = try { Backup.export(context, core, includeKeys, c) } catch (e: Throwable) { null }
                ui.post {
                    busy = false
                    if (bytes == null) {
                        msg = "打包失败"
                    } else if (bytes.size > Backup.MAX_BYTES) {
                        msg = "备份太大（超过 100MB），请先清理“我的文件”或“我的工具”再试"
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
            OutlinedTextField(
                modifier = Modifier.fillMaxWidth(),
                value = importCode,
                onValueChange = { importCode = it },
                label = { Text("恢复码（如 ABCD-EFGH-JKLM-NPQR-STUV）") }
            )
            Button(enabled = !busy && importCode.isNotBlank(), onClick = {
                val bytes = importBytes ?: return@Button
                busy = true
                msg = "恢复中…"
                Thread {
                    val r = try {
                        Backup.import(context, core, bytes, importCode)
                    } catch (e: Throwable) {
                        Backup.Result(false, "恢复没有成功，已停下。可以换一份备份再试。")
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
            title = { Text("恢复码已生成，抄好了吗？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(code, style = MaterialTheme.typography.headlineSmall)
                    Text(
                        "请用笔抄在纸上。不要截图、不要复制、不要发给任何人（剪贴板和输入法可能被别的应用读到）。" +
                            "抄好再点“继续”，点了之后这串码就不会再显示。",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    codeConfirmed = true
                    saver.launch("fds-backup-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.getDefault()).format(Date()) + ".fdsbak")
                }) { Text("我抄好了，继续选保存位置") }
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
            title = { Text("确认把 API Key 放进备份？") },
            text = { Text("API Key 会一起加密进备份。如果备份文件和恢复码一起泄露，就等于泄露了你的 Key，别人可以用它花你的钱。") },
            confirmButton = { TextButton(onClick = { includeKeys = true; keyWarn = false }) { Text("我明白，包含") } },
            dismissButton = { TextButton(onClick = { keyWarn = false }) { Text("不包含") } }
        )
    }
    if (cloudWarn) {
        AlertDialog(
            onDismissRequest = { cloudWarn = false },
            title = { Text("这个位置可能同步到云端") },
            text = { Text("你选的保存位置看起来是网盘或云端目录。备份文件放在那里没问题，但恢复码千万别也存在同一个地方。") },
            confirmButton = { TextButton(onClick = { cloudWarn = false }) { Text("知道了") } }
        )
    }
}
