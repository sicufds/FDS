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
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { msg = "打不开浏览器：$u" }
    }

    fun bg(work: () -> Unit) {
        busy = true
        Thread {
            try { work() } catch (e: Exception) { val m = e.message ?: e.javaClass.simpleName; ui.post { msg = "没成功：$m" } }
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
                TitleInfo("无电脑构建应用", "一步步带你注册 GitHub、拿钥匙，一键建好你自己的安卓应用或网页项目。GitHub 会自动打包，做好了直接在这里下载安装或打开网页；之后用开发模式一句话加功能。")
                if (repo.isNotEmpty()) Text("你的项目：$repo", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(if (open) "收起" else "开始", color = MaterialTheme.colorScheme.primary)
        }
    }

    // 点“开始”后，引导在屏幕中间的弹窗里
    PopPanel(visible = open, onDismiss = { open = false; onDismiss?.invoke() }) {
        PanelTitle("无电脑构建应用")
        if (!hasToken) {
            Text("第 1 步：注册 GitHub（已经有账号就跳过）", style = MaterialTheme.typography.titleSmall)
            Text(
                "GitHub 是免费存代码、帮你自动打包应用的地方。注册要你自己来：填邮箱、设密码、起个用户名，再输入邮箱收到的验证码。" +
                    "国内有时打开很慢，多等一会儿或换个网络。",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedButton(onClick = { openUrl("https://github.com/signup") }) { Text("打开 GitHub 注册页") }

            Text("第 2 步：拿钥匙（令牌），只要做一次", style = MaterialTheme.typography.titleSmall)
            Text(
                "点下面的按钮会打开已经勾好权限的页面（登录后）：Expiration 选 90 days 或 No expiration，拉到最底点绿色的 Generate token，" +
                    "复制那串 ghp_ 开头的字，回来粘贴。钥匙加密存在手机里，只发给 GitHub，别给任何人看。",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedButton(onClick = { openUrl("https://github.com/settings/tokens/new?scopes=repo,workflow&description=FDS") }) { Text("打开拿钥匙的页面") }
            OutlinedTextField(
                value = tokenInput, onValueChange = { tokenInput = it.trim().take(300) },
                label = { Text("粘贴钥匙（ghp_ 开头）") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            Button(enabled = !busy && tokenInput.length >= 20, onClick = {
                val t = tokenInput
                bg {
                    val miss = Starter.missingScopes(t)
                    if (miss.isNotEmpty()) {
                        ui.post { msg = "这把钥匙少勾了：" + miss.joinToString("、") + "。请重新打开拿钥匙的页面，按默认勾好的生成一把新的" }
                        return@bg
                    }
                    val login = GitHub.whoami(t)
                    vault.save(t, GitHub.SLOT)
                    ui.post { hasToken = true; tokenInput = ""; msg = "钥匙能用，你好 $login！" }
                }
            }) { Text(if (busy) "正在检查…" else "保存并检查") }
        } else {
            Text("第 3 步：选一个起点", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (k in Starter.Kind.values()) {
                    FilterChip(selected = kind == k, onClick = {
                        if (name == kind.defaultName) name = k.defaultName
                        kind = k
                    }, label = { Text(k.title) })
                }
            }
            Text(
                if (kind == Starter.Kind.ANDROID) "一个能装在手机上的应用。每次改动 GitHub 会自动打包，第一次大约 5 分钟。仓库是私有的，只有你看得到。"
                else "一个有网址的网页（清单小工具），发给朋友就能打开。几十秒就好。网页和代码是公开的，别放隐私。",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedTextField(
                value = name, onValueChange = { name = it.take(60) },
                label = { Text("项目名（英文、数字、-）") },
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
                            msg = "项目建好了：${c.repo}。开发模式已经指向它。"
                        }
                    } catch (e: Starter.RepoExists) {
                        ui.post { exists = e; msg = "" }
                    }
                }
            }) { Text(if (busy) "正在建…" else "建好我的项目") }
            exists?.let { ex ->
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("你的 GitHub 上已经有 " + ex.repo + " 了", style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (ex.fromFds) "看起来是以前用 FDS 建的项目，可以直接接着用。"
                            else if (ex.empty) "它几乎是空的（只有说明文件），多半是上次没建完。点“放进起步代码”就能接着建好，不用删。"
                            else "它不像是 FDS 建的项目：直接用的话，自动打包和“看成果”可能用不了。",
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (ex.empty) Button(enabled = !busy, onClick = {
                            val k = kind
                            bg {
                                val c = Starter.fill(ctx, GitHub.token(ctx), k, ex.repo) { line -> ui.post { msg = line + "…" } }
                                ui.post {
                                    exists = null
                                    repo = c.repo; lastKind = c.kind.id; pages = c.pagesUrl
                                    msg = "起步代码放好了：${c.repo}。开发模式已经指向它。"
                                }
                            }
                        }) { Text("放进起步代码") }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = !busy, onClick = {
                                val k = kind
                                bg {
                                    val c = Starter.useExisting(ctx, GitHub.token(ctx), k, ex.repo)
                                    ui.post {
                                        exists = null
                                        repo = c.repo; lastKind = c.kind.id; pages = c.pagesUrl
                                        msg = "好了，接着用 ${c.repo}。开发模式已经指向它。"
                                    }
                                }
                            }) { Text("直接用它") }
                            OutlinedButton(enabled = !busy, onClick = { askDelete = true }) { Text("删掉重建") }
                        }
                        TextButton(onClick = { exists = null; name = "" }) { Text("换个名字") }
                    }
                }
                if (askDelete) AlertDialog(
                    onDismissRequest = { askDelete = false },
                    title = { Text("永久删除 " + ex.repo + "？") },
                    text = { Text("GitHub 上这个仓库里的代码、提交记录、打包结果会全部删掉，不能恢复。删完会用同样的名字重新建一个干净的起步项目。\n\n第一次删可能会提示令牌缺“删除仓库”权限，按提示开一下就行。") },
                    confirmButton = { TextButton(onClick = {
                        askDelete = false
                        val k = kind
                        val n = ex.repo.substringAfter('/')
                        bg {
                            val c = Starter.recreate(ctx, GitHub.token(ctx), k, n) { line -> ui.post { msg = line + "…" } }
                            ui.post {
                                exists = null
                                repo = c.repo; lastKind = c.kind.id; pages = c.pagesUrl
                                msg = "已经删掉旧的、重新建好了：${c.repo}。"
                            }
                        }
                    }) { Text("删除并重建", color = MaterialTheme.colorScheme.error) } },
                    dismissButton = { TextButton(onClick = { askDelete = false }) { Text("取消") } }
                )
                if (msg.contains("delete_repo")) {
                    TextButton(onClick = { openUrl(Starter.TOKEN_URL_WITH_DELETE) }) { Text("去开删除权限") }
                    OutlinedTextField(
                        value = tokenInput, onValueChange = { tokenInput = it.trim().take(300) },
                        label = { Text("粘贴新钥匙（勾了 delete_repo 的）") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    Button(enabled = !busy && tokenInput.length >= 20, onClick = {
                        val t = tokenInput
                        bg {
                            GitHub.whoami(t)
                            vault.save(t, GitHub.SLOT)
                            ui.post { tokenInput = ""; msg = "新钥匙存好了，再点一次“删掉重建”" }
                        }
                    }) { Text("换上新钥匙") }
                }
            }
        }

        if (repo.isNotEmpty()) {
            Text("第 4 步：看成果", style = MaterialTheme.typography.titleSmall)
            val line = when {
                !hasToken -> "先完成第 2 步，才能看到打包状态"
                lastKind == "web" && state == "success" -> "网页已经上线：$pages"
                lastKind == "web" -> "网页正在开通（第一次一般 1～2 分钟）…"
                state == "success" -> "打包成功，可以下载安装了"
                state == "failure" -> "打包失败了。打开下面的开发模式，回到对话说“构建失败了，帮我修”，AI 会读报错修好"
                state == "running" -> "GitHub 正在打包（第一次大约 5 分钟），这里会自动刷新…"
                else -> "正在查看打包状态…"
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
                                if (!Updater.install(ctx, f)) msg = "先在系统里允许 FDS 安装应用，回来再点一次"
                            }
                        }
                    }) { Text("下载并安装") }
                }
                OutlinedButton(onClick = { openUrl("https://github.com/$repo") }) { Text("在 GitHub 打开") }
            }
            Text("第 5 步：加功能", style = MaterialTheme.typography.titleSmall)
            Text("打开开发模式，再回到对话里直接说，比如“加一个记账页面”。不改代码时记得关掉。", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            DevModeRow(how = false)
        }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
}
