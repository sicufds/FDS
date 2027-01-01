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

// 工作流的编辑和进度面板

/** 卡片标题加说明：说明默认收起，点标题，箭头转向下方，说明渐显并展开。 */
@Composable
fun TitleHint(title: String, hint: String) {
    var open by remember { mutableStateOf(false) }
    val angle by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (open) 90f else 0f,
        animationSpec = androidx.compose.animation.core.tween(250),
        label = "hintArrow"
    )
    Column {
        androidx.compose.foundation.layout.Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { open = !open }
                .padding(vertical = 4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text("▶", style = MaterialTheme.typography.bodySmall, modifier = Modifier.rotate(angle))
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = open,
            enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(300)) +
                androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(300)),
            exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(200)) +
                androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(200))
        ) {
            Text(hint, style = MaterialTheme.typography.bodySmall)
        }
    }
}


@Composable
internal fun WorkflowCard(onRun: (String) -> Unit) {
    val context = LocalContext.current
    val confirm = rememberConfirm()
    var list by remember { mutableStateOf(app.fds.Workflows.load(context)) }
    var editing by remember { mutableStateOf<app.fds.Workflow?>(null) }
    var isNew by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    FdsCard {
        TitleHint(
            "工作流",
            "将常用流程保存为模板，由 AI 按顺序执行。步骤为文字描述，不绑定具体工具，操作类步骤仍需您批准。" +
                "也可对 AI 说「将刚才的操作保存为模板」。可设置每日定时，定时任务在后台执行，仅支持查询天气、日程、新闻及发送通知等只读操作。"
        )
        if (list.isEmpty()) Text("暂无模板", style = MaterialTheme.typography.bodyMedium)
        list.forEach { w ->
            Text("《${w.name}》${w.steps.size} 步" + if (w.hour >= 0) "，每天 %02d:%02d".format(w.hour, w.minute) else "", style = MaterialTheme.typography.bodyMedium)
            Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = { app.fds.WorkflowRuns.prepare(w); onRun(app.fds.Workflows.toPrompt(w)) }) { Text("运行") }
                TextButton(onClick = { editing = w; isNew = false }) { Text("编辑") }
                TextButton(onClick = { confirm.ask("删除《${w.name}》？", "${w.steps.size} 步将全部删除" + if (w.hour >= 0) "，每日定时同时取消。" else "。") { app.fds.Workflows.delete(context, w.name); list = app.fds.Workflows.load(context) } }) { Text("删除") }
            }
        }
        Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = { editing = app.fds.Workflow("", emptyList()); isNew = true }) { Text("新建模板") }
            if (list.none { it.name == app.fds.Workflows.EXAMPLE.name }) {
                TextButton(onClick = { app.fds.Workflows.save(context, app.fds.Workflows.EXAMPLE); list = app.fds.Workflows.load(context) }) { Text("添加示例：每日早间信息整理") }
            }
        }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall)
    }
    editing?.let { w ->
        var name by remember(w) { mutableStateOf(w.name) }
        var steps by remember(w) { mutableStateOf(w.steps.joinToString("\n")) }
        var wrong by remember(w) { mutableStateOf("") }
        var time by remember(w) { mutableStateOf(if (w.hour >= 0) "%02d:%02d".format(w.hour, w.minute) else "") }
        androidx.compose.material3.AlertDialog(
            properties = TypedDialog,
            onDismissRequest = { editing = null },
            title = { Text(if (isNew) "新建模板" else "编辑模板") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, label = { Text("名称") }, singleLine = true)
                    OutlinedTextField(value = steps, onValueChange = { steps = it.take(12_000) }, label = { Text("步骤（每行一步）") }, minLines = 4)
                    OutlinedTextField(value = time, onValueChange = { time = it.take(5) }, label = { Text("每日定时（如 07:30，可留空）") }, singleLine = true)
                    if (wrong.isNotEmpty()) Text(wrong, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val at = app.fds.Workflows.time(time)
                    val h = at?.first ?: -2; val mi = at?.second ?: 0
                    val st = app.fds.Workflows.splitSteps(steps)
                    if (name.isBlank() || st.isEmpty()) wrong = "请填写名称和步骤"
                    else if (st.size > app.fds.Workflows.STEPS) wrong = "最多 ${app.fds.Workflows.STEPS} 步，当前 ${st.size} 步，请合并或删减"
                    else if (at == null) wrong = "时间格式错误，应为 07:30"
                    else if (app.fds.Workflows.taken(app.fds.Workflows.load(context), name.trim(), if (isNew) null else w.name))
                        wrong = "已有名为《${name.trim()}》的模板，请使用其他名称，以免覆盖其步骤和定时"
                    else {
                        // 先存上再删旧的，没存成就留在这里改
                        val said = app.fds.Workflows.save(context, app.fds.Workflow(name.trim(), st, h, mi)).orEmpty()
                        list = app.fds.Workflows.load(context)
                        if (list.none { it.name == name.trim() && it.steps == st }) wrong = said
                        else {
                            if (!isNew && w.name != name.trim()) app.fds.Workflows.delete(context, w.name)
                            msg = said.ifEmpty { "已保存" }; list = app.fds.Workflows.load(context); editing = null
                        }
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } }
        )
    }
}

/** 行动页和「定时任务」页：最近一次工作流的进度和汇总（没有记录就什么都不显示）。 */
@Composable
internal fun WorkflowRunHost() {
    val context = LocalContext.current
    var run by remember { mutableStateOf(app.fds.WorkflowRuns.load(context)) }
    var notifyOn by remember { mutableStateOf(app.fds.WorkflowRuns.notifyEnabled(context)) }
    var saveOn by remember { mutableStateOf(app.fds.WorkflowRuns.saveEnabled(context)) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        // 读文件放到后台线程；没有任务在跑时慢慢看（5 秒），有任务在跑才每 1.5 秒刷新
        while (true) {
            run = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.fds.WorkflowRuns.load(context) }
            kotlinx.coroutines.delay(if (run?.finished == false) 1500 else 5000)
        }
    }
    run?.let { r -> WorkflowRunPanel(r, app.fds.WorkflowRuns.isInterrupted(r), notifyOn, saveOn,
        onToggleNotify = { notifyOn = !notifyOn; app.fds.WorkflowRuns.setNotifyEnabled(context, notifyOn) },
        onToggleSave = { saveOn = !saveOn; app.fds.WorkflowRuns.setSaveEnabled(context, saveOn) },
        onClear = { app.fds.WorkflowRuns.clear(context); run = null }) }
}

/** 点通知打开后弹出的汇总：不用再去找，直接看到结果。 */
@Composable
internal fun WorkflowResultDialog(onDismiss: () -> Unit, onOpenTools: () -> Unit) {
    val context = LocalContext.current
    val r = remember { app.fds.WorkflowRuns.load(context) } ?: run { onDismiss(); return }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("《${r.name}》" + if (r.finished) app.fds.WorkflowRuns.state(r) else "进行中") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                r.steps.forEachIndexed { i, s ->
                    val icon = app.fds.WorkflowRuns.icon(s.status)
                    Text("$icon ${i + 1}. ${s.text}", style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(10.dp))
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(r.summary.ifBlank { "无汇总内容。" }, style = MaterialTheme.typography.bodyMedium)
                }
                if (r.file.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("📄 已保存至：" + r.file, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("确定") } },
        dismissButton = { TextButton(onClick = onOpenTools) { Text("前往工具页查看流程") } }
    )
}

/** 工作流运行面板：每一步的进度（流程图）+ 最后的汇总。 */
@Composable
private fun WorkflowRunPanel(r: app.fds.WfRun, interrupted: Boolean, notifyOn: Boolean, saveOn: Boolean, onToggleNotify: () -> Unit, onToggleSave: () -> Unit, onClear: () -> Unit) {
    FdsCard {
        val state = when {
            r.finished -> app.fds.WorkflowRuns.state(r)
            interrupted -> "已中断"
            else -> "进行中…"
        }
        Text("《${r.name}》$state", style = MaterialTheme.typography.titleMedium)
        r.steps.forEachIndexed { i, s ->
            val icon = when (s.status) {
                "done" -> "✅"
                "doing" -> "⏳"
                "failed" -> "❌"
                "skipped" -> "⏭"
                "unknown" -> "❔"
                else -> "⚪"
            }
            Text("$icon ${i + 1}. ${s.text}", style = MaterialTheme.typography.bodyMedium)
            if (s.note.isNotBlank()) Text("　　" + s.note, style = MaterialTheme.typography.bodySmall)
            if (i < r.steps.size - 1) Text("　↓", style = MaterialTheme.typography.bodySmall)
        }
        if (r.summary.isNotBlank()) {
            Text("汇总", style = MaterialTheme.typography.titleSmall)
            androidx.compose.foundation.text.selection.SelectionContainer { Text(r.summary, style = MaterialTheme.typography.bodyMedium) }
        } else if (r.finished) {
            Text("无汇总内容。", style = MaterialTheme.typography.bodySmall)
        }
        if (r.file.isNotEmpty()) Text("📄 已保存至：" + r.file, style = MaterialTheme.typography.bodySmall)
        Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = onToggleNotify) { Text(if (notifyOn) "完成时发通知：开" else "完成时发通知：关") }
            TextButton(onClick = onToggleSave) { Text(if (saveOn) "保存为文件：开" else "保存为文件：关") }
            if (r.finished || interrupted) TextButton(onClick = onClear) { Text("清除记录") }
        }
    }
}
