package app.fds

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import app.fds.tools.dev.DevMode

/**
 * “让 AI 做事”输入框下面的一排开关：先出方案 / AI 团队 / AI 议会。
 * 以前分散在悬浮球、AI 团队里，找不到在哪关；现在放在一起，一眼看出开了哪些、会不会多花 token。
 */
@Composable
fun HowRow() {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var plan by remember { mutableStateOf(prefs.getBoolean("work_mode", false)) }
    var team by remember { mutableStateOf(Team.enabled(prefs)) }
    var council by remember { mutableStateOf(prefs.getBoolean(app.fds.team.Council.PREF_ON, false)) }
    val items = listOf(
        Triple("先制定方案", plan, { v: Boolean -> plan = v; prefs.edit().putBoolean("work_mode", v).apply() }),
        Triple("AI 团队", team, { v: Boolean -> team = v; prefs.edit().putBoolean("team_on", v).apply() }),
        Triple("AI 议会", council, { v: Boolean -> council = v; prefs.edit().putBoolean(app.fds.team.Council.PREF_ON, v).apply() })
    )
    Text("执行方式", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        for ((label, on, set) in items) {
            app.fds.OutlinedButton(onClick = { set(!on) }, modifier = Modifier.padding(end = 6.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                Text((if (on) "✓ " else "") + label, color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    val n = items.count { it.second }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (n == 0) "当前：直接执行，token 消耗最低。" else "已开启 $n 项：执行前将多次调用 AI，结果更稳定但消耗更多 token；按配方执行时不启用。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f)
        )
        if (n > 0) androidx.compose.material3.TextButton(onClick = { for (it in items) it.third(false) }) { Text("全部关闭") }
    }
}

/** “让 AI 做事”卡片里的开发模式开关：打开后，这次任务按改代码的固定流程做（先给你看方案）。 */
@Composable
fun DevModeRow(how: Boolean = true) {
    if (how) HowRow()
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var on by remember { mutableStateOf(DevMode.on(prefs)) }
    var repo by remember { mutableStateOf(DevMode.repo(prefs)) }
    var bad by remember { mutableStateOf(false) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TitleInfo(
                "开发模式",
                "由 AI 修改 GitHub 仓库代码：先阅读代码并提供方案，经您同意后修改、提交并等待构建；构建失败时自动读取报错并修复（最多 3 轮），完成后下载 APK。\n需先连接 GitHub；如未连接，请前往「工具与扩展 → 无电脑构建应用」。",
                modifier = Modifier.weight(1f)
            )
            Switch(checked = on, onCheckedChange = {
                on = it
                prefs.edit().putBoolean(DevMode.KEY_ON, it).apply()
            })
        }
        if (on) {
            OutlinedTextField(
                value = repo,
                onValueChange = { v ->
                    repo = v.trim().take(200)
                    val n = DevMode.normalizeRepo(repo)
                    bad = repo.isNotEmpty() && n == null
                    prefs.edit().putString(DevMode.KEY_REPO, n ?: "").apply()
                },
                singleLine = true,
                isError = bad,
                label = { Text(if (bad) "格式为 用户名/仓库名，例如 alice/my-app" else "仓库（用户名/仓库名，未填写时将询问）") },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
