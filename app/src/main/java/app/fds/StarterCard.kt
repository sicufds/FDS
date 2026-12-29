package app.fds

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.fds.core.ai.KeyVault
import app.fds.tools.dev.GitHub
import app.fds.tools.dev.Starter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 无电脑构建应用：一站式引导。
 * 1 注册 GitHub（只能用户自己来）→ 2 拿令牌（打开已经勾好权限的页面）→ 3 选模板建项目 → 4 等构建、装 APK / 打开网页。
 */
@Composable
fun StarterCard(openNow: Boolean = false, onDismiss: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    val vault = remember { KeyVault(ctx) }
    val ui = remember { Handler(Looper.getMainLooper()) }
    // onDismiss 不为空：从工作台的入口直接打开弹窗，不画卡片
    var open by remember { mutableStateOf(openNow) }
    var hasToken by remember { mutableStateOf(vault.hasKey(GitHub.SLOT)) }
    var tokenInput by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(Starter.Kind.ANDROID) }
    var name by remember { mutableStateOf(Starter.Kind.ANDROID.defaultName) }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var repo by remember { mutableStateOf(prefs.getString(Starter.KEY_LAST_REPO, "") ?: "") }
    var lastKind by remember { mutableStateOf(prefs.getString(Starter.KEY_LAST_KIND, "") ?: "") }
    var pages by remember { mutableStateOf(prefs.getString(Starter.KEY_LAST_URL, "") ?: "") }
    var state by remember { mutableStateOf("") }
    // 同名仓库已存在时：直接用 / 删掉重建 / 换个名字
    var exists by remember { mutableStateOf<Starter.RepoExists?>(null) }
    var askDelete by remember { mutableStateOf(false) }

    fun openUrl(u: String) {
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { msg = "无法打开浏览器：$u" }
    }

    fun bg(work: () -> Unit) {
        busy = true
        Thread {
            try { work() } catch (e: Exception) { val m = e.message ?: e.javaClass.simpleName; ui.post { msg = "操作失败：$m" } }
            ui.post { busy = false }
        }.start()
    }

    // 建好项目后，每 15 秒看一次构建 / 网页好了没
    LaunchedEffect(repo, open) {
        if (!open || repo.isEmpty()) return@LaunchedEffect
        while (true) {
            val token = try { GitHub.token(ctx) } catch (e: Exception) { "" }
            if (token.isEmpty()) break
            val s = withContext(Dispatchers.IO) {
                try {
                    if (lastKind == "web") (if (Starter.pagesReady(pages)) "success" else "running")
                    else Starter.buildState(token, repo)
                } catch (e: Exception) { "" }
            }
            state = s
            if (s == "success" || s == "failure") break
            delay(15_000)
        }
    }

    if (onDismiss == null) FdsCard {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { open = !open }) {
            Column(modifier = Modifier.weight(1f)) {
                TitleInfo("无电脑构建应用", "引导注册 GitHub、获取令牌，并创建您的安卓应用或网页项目。GitHub 自动打包，完成后可在此下载安装或打开网页；后续可通过开发模式添加功能。")
                if (repo.isNotEmpty()) Text("您的项目：$repo", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(if (open) "收起" else "开始", color = MaterialTheme.colorScheme.primary)
        }
    }

    // 点“开始”后，引导在屏幕中间的弹窗里
    PopPanel(visible = open, onDismiss = { open = false; onDismiss?.invoke() }) {
        PanelTitle("无电脑构建应用")
        if (!hasToken) {
            Text("第 1 步：注册 GitHub（已有账号可跳过）", style = MaterialTheme.typography.titleSmall)
            Text(
                "GitHub 提供免费的代码托管和自动打包服务。注册需由您本人完成：填写邮箱、设置密码和用户名，并输入邮箱验证码。" +
                    "部分地区访问较慢，请耐心等待或更换网络。",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedButton(onClick = { openUrl("https://github.com/signup") }) { Text("打开 GitHub 注册页") }

            Text("第 2 步：获取令牌（仅需一次）", style = MaterialTheme.typography.titleSmall)
            Text(
                "点击下方按钮，登录后打开已预选权限的页面：Expiration 选择 90 days 或 No expiration，点击页面底部的 Generate token，" +
                    "复制以 ghp_ 开头的字符串并返回粘贴。令牌加密保存在本机，仅发送至 GitHub，请勿提供给他人。",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedButton(onClick = { openUrl("https://github.com/settings/tokens/new?scopes=repo,workflow&description=FDS") }) { Text("打开令牌页面") }
            OutlinedTextField(
                value = tokenInput, onValueChange = { tokenInput = it.trim().take(300) },
                label = { Text("粘贴令牌（以 ghp_ 开头）") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            Button(enabled = !busy && tokenInput.length >= 20, onClick = {
                val t = tokenInput
                bg {
                    val miss = Starter.missingScopes(t)
                    if (miss.isNotEmpty()) {
                        ui.post { msg = "该令牌缺少权限：" + miss.joinToString("、") + "。请重新打开令牌页面，按默认选项生成新令牌" }
                        return@bg
                    }
                    val login = GitHub.whoami(t)
                    vault.save(t, GitHub.SLOT)
                    ui.post { hasToken = true; tokenInput = ""; msg = "令牌有效，账号：$login" }
                }
            }) { Text(if (busy) "正在检查…" else "保存并验证") }
        } else {
            Text("第 3 步：选择起始模板", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (k in Starter.Kind.values()) {
                    FilterChip(selected = kind == k, onClick = {
                        if (name == kind.defaultName) name = k.defaultName
                        kind = k
                    }, label = { Text(k.title) })
                }
            }
            Text(
                if (kind == Starter.Kind.ANDROID) "可安装的安卓应用。每次改动由 GitHub 自动打包，首次约需 5 分钟。仓库为私有，仅您可见。"
                else "具有独立网址的网页（清单工具），可分享访问，数十秒即可完成。网页和代码为公开状态，请勿包含隐私信息。",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedTextField(
                value = name, onValueChange = { name = it.take(60) },
                label = { Text("项目名称（英文、数字、-）") },
                isError = name.isNotEmpty() && Starter.safeName(name) == null,
                singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            Button(enabled = !busy && Starter.safeName(name) != null, onClick = {
                val k = kind
                val n = Starter.safeName(name) ?: return@Button
                state = ""
                exists = null
                bg {
                    val token = GitHub.token(ctx)
                    try {
                        val c = Starter.create(ctx, token, k, n) { line -> ui.post { msg = line + "…" } }
                        ui.post {
                            repo = c.repo; lastKind = c.kind.id; pages = c.pagesUrl
                            msg = "项目已创建：${c.repo}。开发模式已指向该仓库。"
                        }
                    } catch (e: Starter.RepoExists) {
                        ui.post { exists = e; msg = "" }
                    }
                }
            }) { Text(if (busy) "正在创建…" else "创建项目") }
            exists?.let { ex ->
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("您的 GitHub 中已存在 " + ex.repo + "!|", style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (ex.fromFds) "该仓库可能由 FDS 创建，可直接使用。"
                            else if (ex.empty) "该仓库仅含说明文件，可能是上次创建未完成。点击「写入起始代码」可继续，无需删除。"
                            else "该仓库可能并非由 FDS 创建，直接使用时，自动打包和「查看成果」可能不可用。",
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (ex.empty) Button(enabled = !busy, onClick = {
                            val k = kind
                            bg {
                                val c = Starter.fill(ctx, GitHub.token(ctx), k, ex.repo) { line -> ui.post { msg = line + "…" } }
                                ui.post {
                                    exists = null
                                    repo = c.repo; lastKind = c.kind.id; pages = c.pagesUrl
                                    msg = "起始代码已写入：${c.repo}。开发模式已指向该仓库。"
                                }
                            }
                        }) { Text("写入起始代码") }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = !busy, onClick = {
                                val k = kind
                                bg {
                                    val c = Starter.useExisting(ctx, GitHub.token(ctx), k, ex.repo)
                                    ui.post {
                                        exists = null
                                        repo = c.repo; lastKind = c.kind.id; pages = c.pagesUrl
                                        msg = "已选用 ${c.repo}。开发模式已指向该仓库。"
                                    }
                                }
                            }) { Text("直接使用") }
                            OutlinedButton(enabled = !busy, onClick = { askDelete = true }) { Text("删除并重建") }
                        }
                        TextButton(onClick = { exists = null; name = "" }) { Text("更换名称") }
                    }
                }
                if (askDelete) AlertDialog(
                    onDismissRequest = { askDelete = false },
                    title = { Text("永久删除 " + ex.repo + "？") },
                    text = { Text("该仓库的代码、提交记录和打包结果将全部删除，无法恢复。随后将以相同名称重新创建项目。\n\n首次删除时如提示令牌缺少「删除仓库」权限，请按提示开启。") },
                    confirmButton = { TextButton(onClick = {
                        askDelete = false
                        val k = kind
                        val n = ex.repo.substringAfter('/')
                        bg {
                            val c = Starter.recreate(ctx, GitHub.token(ctx), k, n) { line -> ui.post { msg = line + "…" } }
                            ui.post {
                                exists = null
                                repo = c.repo; lastKind = c.kind.id; pages = c.pagesUrl
                                msg = "已删除并重新创建：${c.repo}。"
                            }
                        }
                    }) { Text("删除并重建", color = MaterialTheme.colorScheme.error) } },
                    dismissButton = { TextButton(onClick = { askDelete = false }) { Text("取消") } }
                )
                if (msg.contains("delete_repo")) {
                    TextButton(onClick = { openUrl(Starter.TOKEN_URL_WITH_DELETE) }) { Text("前往开启删除权限") }
                    OutlinedTextField(
                        value = tokenInput, onValueChange = { tokenInput = it.trim().take(300) },
                        label = { Text("粘贴新令牌（含 delete_repo 权限）") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    Button(enabled = !busy && tokenInput.length >= 20, onClick = {
                        val t = tokenInput
                        bg {
                            GitHub.whoami(t)
                            vault.save(t, GitHub.SLOT)
                            ui.post { tokenInput = ""; msg = "新令牌已保存，请再次点击「删除并重建」" }
                        }
                    }) { Text("更换令牌") }
                }
            }
        }

        if (repo.isNotEmpty()) {
            Text("第 4 步：查看成果", style = MaterialTheme.typography.titleSmall)
            val line = when {
                !hasToken -> "请先完成第 2 步，再查看打包状态"
                lastKind == "web" && state == "success" -> "网页已上线：$pages"
                lastKind == "web" -> "网页正在开通（首次约需 1~2 分钟）…"
                state == "success" -> "打包成功，可下载安装"
                state == "failure" -> "打包失败。请开启下方的开发模式，返回对话输入「构建失败，请修复」，AI 将读取报错并处理"
                state == "running" -> "GitHub 正在打包（首次约需 5 分钟），状态将自动刷新…"
                else -> "正在查询打包状态…"
            }
            Text(line, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (lastKind == "web") {
                    OutlinedButton(enabled = pages.isNotEmpty(), onClick = { openUrl(pages) }) { Text("打开网页") }
                } else {
                    OutlinedButton(enabled = !busy && state == "success", onClick = {
                        val r = repo
                        bg {
                            val f = Starter.downloadApk(ctx, GitHub.token(ctx), r)
                            ui.post {
                                msg = "已下载：" + f.name
                                if (!Updater.install(ctx, f)) msg = "请先在系统中允许 FDS 安装应用，再返回重试"
                            }
                        }
                    }) { Text("下载并安装") }
                }
                OutlinedButton(onClick = { openUrl("https://github.com/$repo") }) { Text("在 GitHub 打开") }
            }
            Text("第 5 步：添加功能", style = MaterialTheme.typography.titleSmall)
            Text("开启开发模式后，返回对话说明需求，例如「添加记账页面」。不修改代码时请关闭。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            DevModeRow(how = false)
        }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
}
