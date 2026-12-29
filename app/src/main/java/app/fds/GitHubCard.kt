package app.fds

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.fds.core.ai.KeyVault
import app.fds.tools.dev.GitHub

/** 工作台里的 GitHub 连接：粘贴令牌、测试。连上后 AI 直接用接口拉代码、提交、看 CI、下载 APK，不用去点网页。 */
@Composable
fun GitHubCard(startOpen: Boolean = false) {
    val ctx = LocalContext.current
    val vault = remember { KeyVault(ctx) }
    var has by remember { mutableStateOf(vault.hasKey(GitHub.SLOT)) }
    var open by remember { mutableStateOf(startOpen) }
    var input by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var starter by remember { mutableStateOf(false) }
    FdsCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("GitHub" + if (has) "（已连接）" else "（未连接）", style = MaterialTheme.typography.titleSmall)
                Text("连接后，AI 可直接修改仓库代码、提交、查看构建结果、修复报错并下载 APK", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { open = !open }) { Text(if (open) "收起" else "设置") }
        }
        if (open) {
            Text(
                "获取令牌（仅需一次）：\n" +
                    "1. 点击「前往 GitHub 获取令牌」并登录。名称和所需权限（repo、workflow）已预填\n" +
                    "2. Expiration 选择 90 days\n" +
                    "3. 点击页面底部的 Generate token，复制以 ghp_ 开头的字符串\n" +
                    "4. 返回此处粘贴并保存\n" +
                    "令牌加密保存在本机，仅发送至 GitHub。请勿提供给任何人。",
                style = MaterialTheme.typography.bodySmall
            )
            TextButton(onClick = {
                try { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/settings/tokens/new?description=FDS&scopes=repo,workflow")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                catch (e: Exception) { msg = "无法打开浏览器，请手动访问 github.com/settings/tokens/new" }
            }) { Text("前往 GitHub 获取令牌") }
            OutlinedTextField(
                value = input, onValueChange = { input = it.trim().take(300) },
                label = { Text(if (has) "已保存（如需更换，请粘贴新令牌）" else "粘贴令牌") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (input.length < 20) { msg = "令牌格式不正确，请检查是否复制完整" }
                    else { vault.save(input, GitHub.SLOT); input = ""; has = true; msg = "已保存，可点击「测试」验证" }
                }) { Text("保存") }
                if (has) TextButton(onClick = {
                    msg = "测试中…"
                    Thread {
                        msg = try {
                            val t = GitHub.token(ctx)
                            "✓ 连接成功：" + GitHub.str(GitHub.obj(GitHub.json(GitHub.call(t, "GET", "/user"))), "login")
                        } catch (e: Exception) { "✗ " + (e.message ?: "连接失败") }
                    }.start()
                }) { Text("测试") }
                if (has) TextButton(onClick = { vault.clear(GitHub.SLOT); has = false; msg = "已删除令牌" }) { Text("删除") }
            }
            if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall)
            Text("使用示例：在「行动」页输入「拉取 用户名/仓库名，将按钮改为蓝色，推送后等待构建，失败则修复，成功后提供 APK」。", style = MaterialTheme.typography.bodySmall)
        }
        SkinLine()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("无电脑构建应用", style = MaterialTheme.typography.titleSmall)
                Text("引导注册账号并新建仓库，由 GitHub 云端编译", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { starter = true }) { Text("开始") }
        }
    }
    // 引导里也能保存令牌，回来时这里跟着变
    if (starter) StarterCard(openNow = true) { starter = false; has = vault.hasKey(GitHub.SLOT) }
}
