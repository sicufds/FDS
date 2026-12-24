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
        Triple("先出方案", plan, { v: Boolean -> plan = v; prefs.edit().putBoolean("work_mode", v).apply() }),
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
            if (n == 0) "现在：直接做，最省 token。" else "开着 $n 项：动手前会先多问几次 AI，更稳但更费 token；做过的事照配方做时不会跑这些。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f)
        )
        if (n > 0) androidx.compose.material3.TextButton(onClick = { for (it in items) it.third(false) }) { Text("都关掉") }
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
                "让 AI 改你 GitHub 仓库里的代码：先读懂代码、给你看方案，你同意后再改 → 提交 → 等构建 → 构建失败自己读报错修（最多 3 轮）→ 把 APK 下载给你。\n要先连上 GitHub；还没有的话，在「工具与扩展 → 无电脑构建应用」里一步步来。",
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
                label = { Text(if (bad) "写成 用户名/仓库名，例如 alice/my-app" else "仓库（用户名/仓库名，不填会问你）") },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
