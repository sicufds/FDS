package app.fds

import android.annotation.SuppressLint
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.fds.account.CloudAccount

/**
 * 「FDS 账号」卡片：注册（先过人机验证）、用恢复码登录、看恢复码、退出、注销。
 * 现在账号只用来以后同步和领东西，不登录也能照常用 FDS 的全部功能。
 */
@Composable
fun CloudAccountCard() {
    val context = LocalContext.current
    val ui = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    var tick by remember { mutableStateOf(0) }
    val logged = remember(tick) { CloudAccount.loggedIn(context) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var newCode by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf(false) }
    var verifyUrl by remember { mutableStateOf<String?>(null) }
    var loginOpen by remember { mutableStateOf(false) }
    var loginText by remember { mutableStateOf("") }
    var showCode by remember { mutableStateOf(false) }
    var askDelete by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }

    fun bg(work: () -> Unit) { busy = true; msg = ""; Thread { try { work() } finally { ui.post { busy = false; tick++ } } }.start() }

    FdsCard {
        TitleHint("FDS 账号", "无需手机号、邮箱和密码。注册后将获得 20 位「恢复码」作为账号凭据，更换设备时用于登录。服务器不保存原文，遗失后无法找回。不登录也可使用 FDS 的全部功能。")
        if (logged) {
            Text("✓ 已登录 · 账号 " + CloudAccount.userId(context).take(8), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            if (showCode) {
                val code = CloudAccount.savedCode(context) ?: ""
                SelectionContainer { Text(code, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleMedium) }
                Text("请勿向任何人提供恢复码，包括自称客服的人员。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = {
                    if (showCode) showCode = false
                    else if (app.fds.account.AppLock.available(context)) app.fds.account.AppLock.prompt(context, "查看恢复码", { showCode = true }, { msg = it })
                    else showCode = true
                }) { Text(if (showCode) "隐藏恢复码" else "查看恢复码") }
                if (showCode) TextButton(onClick = { copyText(context, CloudAccount.savedCode(context) ?: ""); copied = true }) { Text(if (copied) "已复制" else "复制") }
                TextButton(onClick = { CloudAccount.forget(context); showCode = false; msg = "已退出登录。账号仍保留，可使用恢复码重新登录。"; tick++ }) { Text("退出登录") }
                TextButton(onClick = { askDelete = true }) { Text("注销账号", color = MaterialTheme.colorScheme.error) }
            }
        } else {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = {
                    bg {
                        val h = CloudAccount.health(context)
                        when {
                            h == null -> ui.post { msg = CloudAccount.explain(null) }
                            h.optBoolean("turnstile") -> ui.post { verifyUrl = CloudAccount.base(context) + "/v1/verify" }
                            else -> {
                                val (code, why) = CloudAccount.registerDirect(context)
                                ui.post { if (code != null) { newCode = code; saved = false } else msg = why }
                            }
                        }
                    }
                }) { Text(if (busy) "请稍候…" else "注册新账号") }
                TextButton(enabled = !busy, onClick = { loginOpen = true; loginText = "" }) { Text("使用恢复码登录") }
            }
        }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall)
    }

    // 刚注册好：恢复码只在这里完整出现一次，确认存好了才能关
    newCode?.let { code ->
        AlertDialog(
            onDismissRequest = { },
            title = { Text("您的恢复码") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SelectionContainer { Text(code, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleLarge) }
                    Text("恢复码是您的账号凭据，更换设备或重装 FDS 时用于登录。服务器不保存原文，遗失后无法找回。\n\n建议保存至密码管理器或抄录在纸上。本机已加密保存，可在此处再次查看。",
                        style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { copyText(context, code); saved = true }) { Text(if (saved) "已复制 ✓" else "复制恢复码") }
                }
            },
            confirmButton = { TextButton(onClick = { newCode = null; msg = "注册成功，已登录。"; tick++ }) { Text("已妥善保存") } }
        )
    }

    if (loginOpen) {
        AlertDialog(
            properties = TypedDialog,
            onDismissRequest = { if (!busy) loginOpen = false },
            title = { Text("使用恢复码登录") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = loginText, onValueChange = { loginText = it.take(40) }, singleLine = true,
                        label = { Text("XXXX-XXXX-XXXX-XXXX-XXXX") }, modifier = Modifier.fillMaxWidth())
                    Text("不区分大小写，短横线和空格可省略。", style = MaterialTheme.typography.bodySmall)
                    if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = {
                TextButton(enabled = !busy && CloudAccount.valid(loginText), onClick = {
                    val t = loginText
                    bg {
                        val why = CloudAccount.login(context, t)
                        ui.post { if (why == null) { loginOpen = false; msg = "登录成功。" } else msg = why }
                    }
                }) { Text(if (busy) "请稍候…" else "登录") }
            },
            dismissButton = { TextButton(onClick = { loginOpen = false; msg = "" }) { Text("取消") } }
        )
    }

    if (askDelete) {
        AlertDialog(
            onDismissRequest = { if (!busy) askDelete = false },
            title = { Text("注销账号？") },
            text = { Text("服务器上该账号的全部数据将删除，恢复码同时作废，此操作无法撤销。本机的 FDS 数据（记忆、项目、文件）不受影响。") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    bg {
                        val why = CloudAccount.deleteAccount(context)
                        ui.post { askDelete = false; msg = why ?: "账号已注销。" }
                    }
                }) { Text("确认注销", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { askDelete = false }) { Text("取消") } }
        )
    }

    verifyUrl?.let { url ->
        VerifyDialog(url, onResult = { status, body ->
            verifyUrl = null
            val (code, why) = CloudAccount.handleRegister(context, CloudAccount.Reply(status, body))
            if (code != null) { newCode = code; saved = false } else msg = why
            tick++
        }, onCancel = { verifyUrl = null })
    }
}

/** 人机验证：在 FDS 自己的网页窗口里打开账号服务的验证页，页面注册完把结果交回来。 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
fun VerifyDialog(url: String, onResult: (Int, String) -> Unit, onCancel: () -> Unit) {
    val ui = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val host = remember(url) { try { android.net.Uri.parse(url).host ?: "" } catch (e: Exception) { "" } }
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        FdsCard {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("人机验证", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = onCancel) { Text("取消") }
            }
            AndroidView(modifier = Modifier.fillMaxWidth().height(460.dp), factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    webViewClient = WebViewClient()
                    addJavascriptInterface(object {
                        @JavascriptInterface
                        fun result(status: Int, body: String) {
                            // 只认我们自己的验证页交回来的结果
                            ui.post { if ((android.net.Uri.parse(this@apply.url ?: "").host ?: "") == host) onResult(status, body.take(4000)) }
                        }
                    }, "FDS")
                    loadUrl(url)
                }
            })
            Text("验证由 Cloudflare 提供，通常自动完成，少数情况需手动点击。", style = MaterialTheme.typography.bodySmall)
        }
    }
}
