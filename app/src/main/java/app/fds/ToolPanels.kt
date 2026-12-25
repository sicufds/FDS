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
        TitleHint("应用黑白名单", if (isWhite) "白名单模式：AI 只能使用名单里的应用（FDS 自己、桌面、系统界面、输入法不受限）。"
            else "黑名单模式：名单里的应用 AI 永远不能打开、读取、操作，其他应用照常可用。")
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { mode = "black"; save() }) { Text(if (!isWhite) "✓ 黑名单" else "黑名单") }
            TextButton(onClick = { mode = "white"; save() }) { Text(if (isWhite) "✓ 白名单" else "白名单") }
        }
        if (isWhite && white.isEmpty()) {
            Text("白名单还是空的，现在 AI 除了 FDS 自己和桌面哪个应用都用不了，请先添加。", style = MaterialTheme.typography.bodySmall)
        }
        val pm = context.packageManager
        val names = current.map { p ->
            try { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() } catch (e: Exception) { p }
        }.sorted()
        Text(
            if (names.isEmpty()) "名单是空的" else "名单（" + names.size + "）：" + names.joinToString("、"),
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
            title = { Text(if (isWhite) "白名单：勾选允许 AI 用的应用" else "黑名单：勾选禁止 AI 用的应用") },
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
            "把常做的一串事存成模板，一键交给 AI 按顺序做。步骤只是文字，不绑定具体工具，动手的步骤照常需要你批准。" +
                "也可以直接对 AI 说“把刚才做的事存成模板”。可设每天定时，定时在后台跑，只能做查天气、日程、新闻、发通知这类只读的事。"
        )
        if (list.isEmpty()) Text("还没有模板", style = MaterialTheme.typography.bodyMedium)
        list.forEach { w ->
            Text("《${w.name}》${w.steps.size} 步" + if (w.hour >= 0) "，每天 %02d:%02d".format(w.hour, w.minute) else "", style = MaterialTheme.typography.bodyMedium)
            Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = { app.fds.WorkflowRuns.begin(context, w); onRun(app.fds.Workflows.toPrompt(w)) }) { Text("运行") }
                TextButton(onClick = { editing = w; isNew = false }) { Text("编辑") }
                TextButton(onClick = { confirm.ask("删除《${w.name}》？", "${w.steps.size} 步都会删掉" + if (w.hour >= 0) "，每天的定时也会停。" else "。") { app.fds.Workflows.delete(context, w.name); list = app.fds.Workflows.load(context) } }) { Text("删除") }
            }
        }
        Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = { editing = app.fds.Workflow("", emptyList()); isNew = true }) { Text("新建模板") }
            if (list.none { it.name == app.fds.Workflows.EXAMPLE.name }) {
                TextButton(onClick = { app.fds.Workflows.save(context, app.fds.Workflows.EXAMPLE); list = app.fds.Workflows.load(context) }) { Text("添加示例：每天早上整理信息") }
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
                    OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, label = { Text("名字") }, singleLine = true)
                    OutlinedTextField(value = steps, onValueChange = { steps = it.take(3000) }, label = { Text("步骤（一行一步）") }, minLines = 4)
                    OutlinedTextField(value = time, onValueChange = { time = it.take(5) }, label = { Text("每天定时（如 07:30，不需要就留空）") }, singleLine = true)
                    if (wrong.isNotEmpty()) Text(wrong, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val parts = time.trim().split(":", "：")
                    val h = if (time.isBlank()) -1 else parts.getOrNull(0)?.toIntOrNull() ?: -2
                    val mi = parts.getOrNull(1)?.toIntOrNull() ?: 0
                    val st = app.fds.Workflows.splitSteps(steps)
                    if (name.isBlank() || st.isEmpty()) wrong = "名字和步骤都要填"
                    else if (h == -2 || h > 23 || mi !in 0..59) wrong = "定时时间格式不对，应为 07:30"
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
        title = { Text("《${r.name}》" + if (r.finished) (if (r.ok) "完成了" else "没做完") else "进行中") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                r.steps.forEachIndexed { i, s ->
                    val icon = when (s.status) { "done" -> "✅"; "doing" -> "⏳"; "failed" -> "❌"; "skipped" -> "⏭"; else -> "⚪" }
                    Text("$icon ${i + 1}. ${s.text}", style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(10.dp))
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(r.summary.ifBlank { "没有汇总内容。" }, style = MaterialTheme.typography.bodyMedium)
                }
                if (r.file.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text("📄 已存到：" + r.file, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("知道了") } },
        dismissButton = { TextButton(onClick = onOpenTools) { Text("到工具页看流程") } }
    )
}

/** 工作流运行面板：每一步的进度（流程图）+ 最后的汇总。 */
@Composable
private fun WorkflowRunPanel(r: app.fds.WfRun, interrupted: Boolean, notifyOn: Boolean, saveOn: Boolean, onToggleNotify: () -> Unit, onToggleSave: () -> Unit, onClear: () -> Unit) {
    FdsCard {
        val state = when {
            r.finished && r.ok -> "已完成"
            r.finished -> "没做完"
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
            Text("没有汇总内容。", style = MaterialTheme.typography.bodySmall)
        }
        if (r.file.isNotEmpty()) Text("📄 已存到：" + r.file, style = MaterialTheme.typography.bodySmall)
        Row(modifier = Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick = onToggleNotify) { Text(if (notifyOn) "完成时发通知：开" else "完成时发通知：关") }
            TextButton(onClick = onToggleSave) { Text(if (saveOn) "存成文件：开" else "存成文件：关") }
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
            "屏幕上没有文字的图标（比如一个齿轮），AI 弄清它是什么后会记下名字，之后在同一个应用里直接认出来。" +
                "识别靠一段很短的图片指纹，切换黑白/深色模式、调亮度都不影响。只存在这台手机上，不上传；需要先开启“截图识别”。"
        )
        Text("已记住 $count 个图标", style = MaterialTheme.typography.bodyMedium)
        TextButton(enabled = count > 0, onClick = { store.clear(); count = 0 }) { Text("清空标签库") }
    }
}
