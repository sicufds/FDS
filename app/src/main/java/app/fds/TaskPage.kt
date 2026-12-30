package app.fds

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Create
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Star
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material3.Scaffold
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import app.fds.core.ai.Providers
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.fds.tools.screen.FdsAccessibilityService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** “任务”页：正在做的、上一个任务、交接、定时任务、运行记录（从 MainActivity 的 HomeScreen 拆出来）。 */
@Composable
internal fun TaskPage(
    aiRunning: Boolean, lastTask: String, aiAnswer: String, log: List<String>,
    core: FdsCore, runner: AgentRunner,
    onOpenModel: () -> Unit, onRun: (String) -> Unit, onShowLog: () -> Unit, onShowJournal: () -> Unit
) {
    val context = LocalContext.current
    PageHeader("任务", "正在执行、已完成和定时的任务", if (aiRunning) "working" else "done")
    FdsCard {
        Text(if (aiRunning) "执行中…" else "系统就绪", color = MaterialTheme.colorScheme.primary)
        if (lastTask.isNotEmpty()) Text("用户：" + lastTask)
        if (aiRunning) LiveStatusLine(remember { core.registry.descriptors().associate { it.id to it.name } })
        if (aiAnswer.isNotEmpty()) Reveal(aiAnswer) { androidx.compose.foundation.text.selection.SelectionContainer { Column { AnswerText(aiAnswer, 60) } } }
        if (!aiRunning) TaskOutputsList(aiAnswer)
        if (!aiRunning) FailureNotice(aiAnswer, onOpenModel, { onRun(lastTask) }, lastTask, onRun)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (aiRunning) TextButton(onClick = { runner.cancel() }) { Text("停止任务") }
            TextButton(onClick = {
                onShowLog()
            }) { Text("完整日志") }
        }
    }
    TaskConsoleCard(runner, remember { core.registry.descriptors().associate { it.id to it.name } })
    HandoverCard(context.applicationContext as FdsApp, aiRunning) { t -> onRun(t) }
    SchedCard()
    SectionTitle("本次运行记录", "${PersonaStore.shown}的执行记录") { onShowJournal() }
    FdsCard {
        if (log.isEmpty()) Text("（暂无记录）", style = MaterialTheme.typography.bodySmall)
        androidx.compose.foundation.text.selection.SelectionContainer {
            Column { for (line in log) Text(line, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** 定时任务：列表、删除、添加。[withFlows] 为 false 时不列工作流自己的定时，它们在工作流那里改。 */
@Composable
internal fun SchedCard(withFlows: Boolean = true) {
    val context = LocalContext.current; val confirm = rememberConfirm()
    var schedTick by remember { mutableStateOf(0) }
    // 后台做完或失败时，打开着的这一页也跟着变
    androidx.compose.runtime.LaunchedEffect(Unit) { var was = Sched.load(context); while (true) { kotlinx.coroutines.delay(2_000); val now = Sched.load(context); if (now != was) { was = now; schedTick++ } } }
    var schedText by remember { mutableStateOf("") }
    var schedDaily by remember { mutableStateOf(true) }
    var note by remember { mutableStateOf("") }
    FdsCard {
        TitleHint("定时执行任务", "FDS 在预定时间于后台执行只读任务（查询、汇总、计算），并通过通知返回结果。不支持操作手机，需使用 API Key，不支持网页版 AI。执行时间可能因系统省电延迟数分钟；将 FDS 设为「后台不限制」可提高准时率。执行会消耗 token。")
        val tasks = remember(schedTick) { val flows = if (withFlows) emptySet() else app.fds.Workflows.load(context).map { it.schedId }.toSet(); Sched.load(context).filter { it.id !in flows } }
        if (tasks.isEmpty()) Text("（暂无定时任务）", style = MaterialTheme.typography.bodySmall)
        for (t in tasks) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        t.hour.toString().padStart(2, '0') + ":" + t.minute.toString().padStart(2, '0') +
                            (if (t.daily) " 每天 " else " 一次 ") + t.text,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (t.begun > 0) Text("正在执行", style = MaterialTheme.typography.bodySmall)
                    else if (t.said.isNotEmpty()) Text("上次执行失败：" + t.said.removePrefix("执行失败："), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                if (!t.enabled) TextButton(onClick = { Sched.setEnabled(context, t.id, true); schedTick++ }) { Text("重新安排") }
                TextButton(onClick = { confirm.ask("删除这个定时任务？", t.text) { Sched.remove(context, t.id); schedTick++ } }) { Text("删除") }
            }
        }
        if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        OutlinedTextField(
            value = schedText, onValueChange = { schedText = it.take(200) },
            label = { Text("任务内容，例如：查询今日天气并提供穿衣建议") },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { schedDaily = !schedDaily }) { Text(if (schedDaily) "每天" else "仅一次") }
            Button(onClick = {
                if (schedText.isBlank()) return@Button
                android.app.TimePickerDialog(context, { _, h, m ->
                    val id = Sched.add(context, h, m, schedDaily, schedText)
                    if (id != null) { schedText = ""; note = "已添加，结果将通过通知发送。" } else note = if (Sched.load(context).size >= Sched.MAX) "添加失败：最多 ${Sched.MAX} 个，请先删除不需要的任务。" else "添加失败：系统未允许 FDS 设置闹钟，请稍后重试。"
                    schedTick++
                }, 8, 0, true).show()
            }) { Text("选择时间并添加") }
        }
    }
}
