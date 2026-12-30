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

// 工具箱里的弹窗面板：应用黑白名单、工作流、图标标签库（从 MainActivity.kt 搬出来，功能不变）

/** 应用黑白名单：黑名单里的应用 AI 永远不能用；开了白名单则只能用名单里的应用。 */
@Composable
internal fun AppAccessCard(prefs: android.content.SharedPreferences) {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(prefs.getString("app_list_mode", "white") ?: "white") }
    var black by remember { mutableStateOf(prefs.getStringSet("app_black", emptySet()) ?: emptySet()) }
    var white by remember { mutableStateOf(prefs.getStringSet("app_white", emptySet()) ?: emptySet()) }
    var picking by remember { mutableStateOf(false) }
    val isWhite = mode == "white"
    val current = if (isWhite) white else black

    fun save() {
        prefs.edit().putString("app_list_mode", mode).putStringSet("app_black", black).putStringSet("app_white", white).apply()
        app.fds.tools.screen.ScreenPrivacy.load(prefs)
    }

    FdsCard {
        TitleHint("应用黑白名单", if (isWhite) "白名单模式：AI 仅可使用名单中的应用（FDS、桌面、系统界面、输入法不受限制）。"
            else "黑名单模式：AI 不能打开、读取或操作名单中的应用，其他应用不受影响。")
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { mode = "black"; save() }) { Text(if (!isWhite) "✓ 黑名单" else "黑名单") }
            TextButton(onClick = { mode = "white"; save() }) { Text(if (isWhite) "✓ 白名单" else "白名单") }
        }
        if (isWhite && white.isEmpty()) {
            Text("白名单为空，AI 当前仅可使用 FDS 和桌面，请先添加应用。", style = MaterialTheme.typography.bodySmall)
        }
        val pm = context.packageManager
        val names = current.map { p ->
            try { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() } catch (e: Exception) { p }
        }.sorted()
        Text(
            if (names.isEmpty()) "名单为空" else "名单（" + names.size + "）：" + names.joinToString("、"),
            style = MaterialTheme.typography.bodySmall
        )
        TextButton(onClick = { picking = true }) { Text("选择应用") }
    }

    if (picking) {
        val apps = remember {
            val intent = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER)
            @Suppress("DEPRECATION")
            context.packageManager.queryIntentActivities(intent, 0)
                .map { it.activityInfo.packageName to it.loadLabel(context.packageManager).toString() }
                .filter { it.first != context.packageName }
                .distinctBy { it.first }
                .sortedBy { it.second.lowercase() }
        }
        var query by remember { mutableStateOf("") }
        val shown = apps.filter { query.isBlank() || it.second.contains(query, true) || it.first.contains(query, true) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { picking = false },
            title = { Text(if (isWhite) "白名单：选择允许 AI 使用的应用" else "黑名单：选择禁止 AI 使用的应用") },
            text = {
                Column {
                    OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("搜索应用") }, singleLine = true)
                    androidx.compose.foundation.lazy.LazyColumn(modifier = Modifier.height(380.dp)) {
                        items(shown.size) { i ->
                            val (pkg, label) = shown[i]
                            val on = pkg in current
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    val next = if (on) current - pkg else current + pkg
                                    if (isWhite) white = next else black = next
                                    save()
                                },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                androidx.compose.material3.Checkbox(checked = on, onCheckedChange = null)
                                Text(label, modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 8.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { picking = false }) { Text("完成") } }
        )
    }
}


/** 可展开区域的标题：点一下，箭头转向下方，下面的内容渐显并展开。 */
@Composable
fun ExpandHeader(expanded: Boolean, text: String, onClick: () -> Unit) {
    val angle by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = androidx.compose.animation.core.tween(250),
        label = "arrow"
    )
    TextButton(onClick = onClick) {
        Text("▶", modifier = Modifier.rotate(angle))
        Spacer(Modifier.width(6.dp))
        Text(text)
    }
}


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


/** 图标标签库：记着“没有文字的图标叫什么”，只存在本机。 */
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

@Composable
internal fun IconLabelCard() {
    val context = LocalContext.current
    val store = remember { app.fds.tools.screen.IconLabels.get(context) }
    var count by remember { mutableStateOf(store.count()) }
    FdsCard {
        TitleHint(
            "图标标签库",
            "对于没有文字的图标，AI 识别后会记录名称，之后在同一应用中可直接识别。" +
                "通过图像特征识别，不受深色模式和亮度影响。仅保存在本机，不上传；需先开启「截图识别」。"
        )
        Text("已记录 $count 个图标", style = MaterialTheme.typography.bodyMedium)
        TextButton(enabled = count > 0, onClick = { store.clear(); count = 0 }) { Text("清空标签库") }
    }
}
