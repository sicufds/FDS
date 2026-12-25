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
                Text("连上后，AI 能直接改你仓库里的代码、提交、看构建结果、修报错、下载 APK", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { open = !open }) { Text(if (open) "收起" else "设置") }
        }
        if (open) {
            Text(
                "怎么拿令牌（只要做一次）：\n" +
                    "1. 点下面的「去 GitHub 拿令牌」，登录你的 GitHub。名字和要勾的两项（repo、workflow）已经填好\n" +
                    "2. Expiration 选 90 days\n" +
                    "3. 拉到最下面点 Generate token，复制那串 ghp_ 开头的字\n" +
                    "4. 回来粘贴到下面，点保存\n" +
                    "令牌加密存在手机里，只发给 GitHub。别发给任何人。",
                style = MaterialTheme.typography.bodySmall
            )
            TextButton(onClick = {
                try { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/settings/tokens/new?description=FDS&scopes=repo,workflow")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                catch (e: Exception) { msg = "打不开浏览器。请自己打开 github.com/settings/tokens/new" }
            }) { Text("去 GitHub 拿令牌") }
            OutlinedTextField(
                value = input, onValueChange = { input = it.trim().take(300) },
                label = { Text(if (has) "已保存（要换就粘贴新的）" else "粘贴令牌") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (input.length < 20) { msg = "这不像令牌，检查一下有没有复制完整" }
                    else { vault.save(input, GitHub.SLOT); input = ""; has = true; msg = "已保存，点“测试”看看能不能用" }
                }) { Text("保存") }
                if (has) TextButton(onClick = {
                    msg = "测试中…"
                    Thread {
                        msg = try {
                            val t = GitHub.token(ctx)
                            "✓ 连上了：" + GitHub.str(GitHub.obj(GitHub.json(GitHub.call(t, "GET", "/user"))), "login")
                        } catch (e: Exception) { "✗ " + (e.message ?: "连不上") }
                    }.start()
                }) { Text("测试") }
                if (has) TextButton(onClick = { vault.clear(GitHub.SLOT); has = false; msg = "已删除令牌" }) { Text("删除") }
            }
            if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall)
            Text("用法：在「行动」页说“把 用户名/仓库名 拉下来，把按钮改成蓝色，推上去等构建，失败就修，成功把 APK 给我”。", style = MaterialTheme.typography.bodySmall)
        }
        SkinLine()
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("无电脑构建应用", style = MaterialTheme.typography.titleSmall)
                Text("还没有项目？带你注册、新建仓库，由 GitHub 云端编译", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { starter = true }) { Text("开始") }
        }
    }
    // 引导里也能保存令牌，回来时这里跟着变
    if (starter) StarterCard(openNow = true) { starter = false; has = vault.hasKey(GitHub.SLOT) }
}
