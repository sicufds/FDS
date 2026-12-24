package app.fds

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.io.File

@Composable
internal fun LocalPluginCard(p: OptionalPackage = OptionalPackage.LLM) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var ready by remember { mutableStateOf<File?>(null) }
    var running by remember { mutableStateOf<Job?>(null) }
    var confirming by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var mb by remember { mutableStateOf(0L) }
    fun current() = p.ready(c)
    var installed by remember { mutableStateOf(current()) }
    LaunchedEffect(installed, ready, confirming) {
        if (installed && !confirming) {
            ready?.delete()
            ready = null
            status = ""
        }
    }
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view) {
        val observer = view.viewTreeObserver
        val listener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { focus ->
            if (focus) installed = current()
        }
        observer.addOnWindowFocusChangeListener(listener)
        onDispose {
            if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener)
            if (!confirming) ready?.delete()
        }
    }
    fun prepare(uri: Uri?) {
        if (running != null || confirming) return
        ready?.delete()
        ready = null
        mb = 0
        status = if (uri == null) "正在下载并校验" else "正在导入并校验"
        running = scope.launch {
            var temp: File? = null
            try {
                withContext(Dispatchers.IO) {
                    temp = p.prepare(c, uri) { bytes ->
                        ensureActive()
                        mb = bytes shr 20
                    }
                }
                ready = temp
                temp = null
                status = "官方文件、版本和签名校验通过"
            } catch (_: CancellationException) {
                status = "已取消"
            } catch (e: Exception) {
                status = if (e is IllegalArgumentException || e is IllegalStateException)
                    e.message ?: "校验失败" else "读取失败。请检查网络或存储空间，也可从本机导入官方 APK。"
            } finally {
                temp?.delete()
                running = null
            }
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) prepare(uri)
    }
    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // 只显示一种状态，以手机上实际装的包为准
        val old = !installed && p.installed(c)
        val state = when {
            installed -> "已安装"
            running != null -> "下载中"
            ready != null -> "已下载，待安装"
            old -> "有更新 · " + p.version
            else -> "未安装"
        }
        Text(p.title + " · $state", style = MaterialTheme.typography.titleMedium)
        Text(if (installed) p.done else p.about,
            style = MaterialTheme.typography.bodySmall)
        if (running != null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (status.isNotBlank()) Text(status + if (running == null) "" else " · $mb MB",
            style = MaterialTheme.typography.bodySmall)
        val apk = ready
        when {
            running != null -> TextButton(onClick = { running?.cancel() }) { Text("取消") }
            installed -> Unit
            apk != null -> {
                Button(enabled = !confirming, onClick = {
                    confirming = true
                    try {
                        Updater.confirmLocalPlugin(c, p, apk) { result ->
                            status = result
                            confirming = false
                        }
                    } catch (_: Exception) {
                        confirming = false
                        status = "无法启动系统安装，请检查安装权限"
                    }
                }) { Text(if (old) "安装更新" else "安装") }
                TextButton(enabled = !confirming, onClick = { apk.delete(); ready = null; status = "" }) { Text("不装了，删掉安装包") }
            }
            else -> {
                Button(onClick = { prepare(null) }, modifier = Modifier.fillMaxWidth()) { Text(if (old) "下载更新" else "下载${p.kind}") }
                OutlinedButton(onClick = { pick.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth()) { Text(p.local) }
            }
        }
    }
}
