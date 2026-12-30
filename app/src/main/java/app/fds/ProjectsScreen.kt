package app.fds

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.selection.SelectionContainer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun copyText(c: android.content.Context, text: String) {
    try {
        (c.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager)
            .setPrimaryClip(android.content.ClipData.newPlainText("FDS 项目模板", text))
    } catch (e: Exception) { }
}

/** 项目类型的小印章：圆里一个符号。 */
@Composable
private fun KindMark(mark: String, selected: Boolean) {
    Box(
        Modifier.size(40.dp).clip(CircleShape)
            .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)),
        contentAlignment = Alignment.Center
    ) {
        Text(mark, style = MaterialTheme.typography.titleMedium,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary)
    }
}

/** 细细的一条进度线。 */
@Composable
internal fun ProgressLine(f: Float) {
    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))) {
        Box(Modifier.fillMaxWidth(f.coerceIn(0f, 1f)).height(4.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.primary))
    }
}

/** 各阶段进度：需求 ✓ · 设计 2/3 · 开发 0/2 */
@Composable
private fun PhaseStrip(p: Projects.Project) {
    val phases = p.steps.map { it.phase }.filter { it.isNotBlank() }.distinct()
    if (phases.isEmpty()) return
    val parts = phases.map { ph ->
        val all = p.steps.filter { it.phase == ph }
        val done = all.count { it.status == "done" }
        Triple(ph, done, all.size)
    }
    val current = parts.firstOrNull { it.second < it.third }?.first
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
        parts.forEachIndexed { i, (ph, done, total) ->
            if (i > 0) Box(Modifier.width(14.dp).height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
            val finished = done == total
            val now = ph == current
            Box(
                Modifier.clip(Round.button)
                    .background(when {
                        now -> MaterialTheme.colorScheme.primary
                        finished -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                        else -> androidx.compose.ui.graphics.Color.Transparent
                    })
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(ph + if (finished) " ✓" else " " + done + "/" + total, style = MaterialTheme.typography.labelMedium,
                    color = when {
                        now -> MaterialTheme.colorScheme.onPrimary
                        finished -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    })
            }
        }
    }
}

/**
 * 项目：短项目（几步、跨几个 App）和超长期项目（做 App、文字游戏推演、模组平衡）。
 * 长期项目有简报、下一步、决定记录、进展、设定、状态和存档。[onAsk] 把一句话交给主 AI。
 */
@Composable
fun ProjectsScreen(canAsk: Boolean, onAsk: (String) -> Unit, tabs: @Composable () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var projects by remember { mutableStateOf(Projects.list(context)) }
    var openId by remember { mutableStateOf<String?>(null) }
    var goalText by remember { mutableStateOf("") }
    var stepText by remember { mutableStateOf("") }
    var kindSel by remember { mutableStateOf("general") }
    var tick by remember { mutableStateOf(0) }
    var showSpec by remember { mutableStateOf(false) }
    var showState by remember { mutableStateOf(false) }
    var askDelete by remember { mutableStateOf(false) }
    var councilText by remember { mutableStateOf("") }
    var roundText by remember { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    var importBad by remember { mutableStateOf(false) }
    var copied by remember(openId) { mutableStateOf(false) }
    var sheet by remember(openId) { mutableStateOf<String?>(null) }
    sheet?.let { t -> androidx.compose.material3.AlertDialog(onDismissRequest = { sheet = null }, title = { Text("模板内容") },
        text = { Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) { Text("以下为将要复制的全部内容。目标和设定按原文带出，请确认其中不含个人信息。", style = MaterialTheme.typography.bodySmall); SelectionContainer { Text(t.replace("\\n", "\n"), style = MaterialTheme.typography.bodySmall) } } },
        confirmButton = { TextButton(onClick = { copyText(context, t); copied = true; sheet = null }) { Text("复制") } }, dismissButton = { TextButton(onClick = { sheet = null }) { Text("取消") } }) }
    var editing by remember { mutableStateOf("") }
    var editText by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var showArchived by remember { mutableStateOf(false) }
    var attach by remember { mutableStateOf(listOf<android.net.Uri>()) }
    var createErr by remember { mutableStateOf("") }
    var adjustText by remember { mutableStateOf("") }
    var editNote by remember { mutableStateOf("") }
    val attachPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<android.net.Uri> -> if (uris.isNotEmpty()) attach = (attach + uris).distinct().take(20) }
    fun refresh() { projects = Projects.list(context); tick++ }
    fun change(p: Projects.Project, what: (Projects.Project) -> Unit) { Projects.edit(context, p, change = what); refresh() }
    /** 改其中一步；AI 刚好换过清单、找不到这一步了，就只刷新并说一声。 */
    fun changeStep(p: Projects.Project, i: Int, s: Projects.Step, what: (Projects.Project, Projects.Step) -> Unit) {
        var found = false
        change(p) { now -> Projects.same(now, i, s)?.let { found = true; what(now, it) } }
        if (!found) done(context, "步骤已更新，请重新点击")
    }
    var editStep by remember { mutableStateOf<Projects.Step?>(null) }
    val open = projects.firstOrNull { it.id == openId }
    val fmt = remember { SimpleDateFormat("M-d HH:mm", Locale.CHINA) }
    androidx.activity.compose.BackHandler(open != null) { openId = null; showSpec = false; showState = false }

    Column(
        modifier = Modifier.systemBarsPadding().padding(20.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 项目列表是「任务记录」的一栏；点开一个项目才是单独的一页
        if (open == null) { SkinHead("任务记录", onBack); tabs() }
        else PageHeader("《" + open.title + "》", Projects.kind(open.kind).label + " · " + open.steps.count { it.status == "done" } + "/" + open.steps.size + " 步", "working")
        if (open != null) TextButton(onClick = { openId = null; showSpec = false; showState = false }) { Text("‹ 返回") }
        if (!canAsk) Text("需要 AI 的操作仅在已配置模型且 AI 空闲时可用。", style = MaterialTheme.typography.bodySmall)

        if (open == null) {
            FdsCard {
                Text("新建项目：选择类型", style = MaterialTheme.typography.titleSmall)
                for (k in Projects.KINDS) {
                    val sel = kindSel == k.id
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(if (sel) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else androidx.compose.ui.graphics.Color.Transparent)
                            .clickable { kindSel = k.id }.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        KindMark(k.mark, sel)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(k.label, style = MaterialTheme.typography.bodyLarge)
                            Text(k.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                OutlinedTextField(
                    value = goalText, onValueChange = { goalText = it },
                    label = { Text("描述项目目标，内容越具体越好") }, modifier = Modifier.fillMaxWidth(), minLines = 2
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (attach.isEmpty()) "可附上已有资料（设定、大纲、表格、PDF 等）" else "已添加 " + attach.size + " 份资料，AI 起草前将先行读取",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    TextButton(onClick = { attachPicker.launch(arrayOf("*/*")) }) { Text("＋ 添加资料") }
                }
                for (u in attach) {
                    val nm = remember(u) { ProjectFileOps.nameAndSize(context, u).first }
                    Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("· " + nm, style = MaterialTheme.typography.bodySmall, maxLines = 1, modifier = Modifier.weight(1f))
                        TextButton(onClick = { attach = attach - u }) { Text("移除") }
                    }
                }
                Button(enabled = canAsk && goalText.isNotBlank(), onClick = {
                    val g = goalText.trim()
                    val p = try { Projects.create(context, Projects.titleFrom(g), g, emptyList(), kindSel) }
                        catch (e: IllegalStateException) { createErr = e.message ?: "无法创建"; null }
                    if (p != null) {
                        val picked = attach
                        goalText = ""; attach = emptyList(); createErr = ""
                        ProjectFileOps.importInBackground(context, Projects.filesDir(context, p), picked) { names, skipped ->
                            refresh(); openId = p.id
                            if (skipped > 0) done(context, "$skipped 份资料添加失败（过大或无法读取，单个文件上限 50 MB）")
                            onAsk(Projects.draftPrompt(p, names))
                        }
                    }
                }) { Text("由${PersonaStore.shown}起草项目") }
                if (createErr.isNotEmpty()) Text(createErr, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("我的项目", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { importing = true; importText = ""; importBad = false }) { Text("从模板导入") }
            }
            PopPanel(visible = importing, onDismiss = { importing = false }) {
                PanelTitle("从模板导入")
                Text("请粘贴完整的模板文本。", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = importText, onValueChange = { importText = it.take(80000) }, minLines = 5, modifier = Modifier.fillMaxWidth(),
                    isError = importBad, label = { Text(if (importBad) "无法读取，请确认是完整的 FDS 模板" else "模板内容") })
                Row {
                    TextButton(enabled = importText.isNotBlank(), onClick = {
                        val n = Projects.importTemplate(context, importText)
                        if (n == null) importBad = true else { importing = false; refresh(); openId = n.id }
                    }) { Text("导入") }
                    TextButton(onClick = { importing = false }) { Text("取消") }
                }
            }
            val archivedN = projects.count { it.archived }
            if (projects.size > 4 || query.isNotEmpty()) OutlinedTextField(value = query, onValueChange = { query = it.take(40) }, singleLine = true,
                label = { Text("搜索项目（标题、目标、简报、下一步）") }, modifier = Modifier.fillMaxWidth())
            if (archivedN > 0 || showArchived) TextButton(onClick = { showArchived = !showArchived }) {
                Text(if (showArchived) "‹ 返回进行中的项目" else "已归档 $archivedN 个 ›")
            }
            val shownProjects = Projects.arrange(projects, query, showArchived)
            if (projects.isEmpty()) Text("暂无项目。", style = MaterialTheme.typography.bodySmall)
            else if (shownProjects.isEmpty()) Text(if (query.isNotEmpty()) "未找到匹配的项目。" else "暂无内容。", style = MaterialTheme.typography.bodySmall)
            for (p in shownProjects) {
                FdsCard {
                    Row(Modifier.fillMaxWidth().clickable { openId = p.id }, verticalAlignment = Alignment.CenterVertically) {
                        KindMark(Projects.kind(p.kind).mark, false)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text((if (p.pinned) "📌 " else "") + p.title, style = MaterialTheme.typography.bodyLarge)
                            ProgressLine(if (p.steps.isEmpty()) 0f else p.steps.count { it.status == "done" }.toFloat() / p.steps.size)
                            Text(Projects.kind(p.kind).label + " · " + p.steps.count { it.status == "done" } + "/" + p.steps.size + " 步" +
                                (if (p.updated > 0) " · " + TimeSense.ago(p.updated) else ""),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (p.next.isNotBlank()) Text("下一步：" + p.next.take(50), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                        Text("›", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.outline)
                    }
                }
            }
        } else {
            val p = open
            val refreshKey = tick
            val long = p.kind != "general"
            FdsCard {
                SelectionContainer { Text("目标：" + p.goal, style = MaterialTheme.typography.bodyMedium) }
                if (long) {
                    Text("简报", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    SelectionContainer { Text(p.brief.ifBlank { "（暂无。AI 完成阶段工作后自动生成，后续仅读取简报，节省 token）" }, style = MaterialTheme.typography.bodySmall) }
                }
                if (p.next.isNotBlank()) Text("下一步：" + p.next, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                PhaseStrip(p)
                Button(enabled = canAsk, onClick = {
                    onAsk(if (long) Projects.continuePrompt(p) else
                        "继续项目《" + p.title + "》：先用 project 工具 action=read 看清单，从第一个没完成的步骤开始做，每做完一步就用 action=step 更新状态和结果，" +
                            "中间产生的文字素材用 save_file 存进项目文件夹。遇到需要我亲自做的步骤、要付费或要登录的地方就停下来告诉我。")
                }) { Text("由${PersonaStore.shown}继续") }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = { editing = "title"; editText = p.title }) { Text("修改标题") }
                    TextButton(onClick = { editing = "goal"; editText = p.goal }) { Text("修改目标") }
                    if (!long) TextButton(onClick = { editing = "next"; editText = p.next }) { Text("修改下一步") }
                }
                OutlinedTextField(value = adjustText, onValueChange = { adjustText = it.take(500) }, minLines = 1,
                    label = { Text("输入调整要求，例如：将第 3 步拆分、增加测试阶段") }, modifier = Modifier.fillMaxWidth())
                TextButton(enabled = canAsk && adjustText.isNotBlank(), onClick = { onAsk(Projects.adjustPrompt(p, adjustText.trim())); adjustText = "" }) {
                    Text("由${PersonaStore.shown}按要求调整")
                }
            }
            ProjectFilesCard(p)

            if (Projects.isGame(p.kind)) {
                Text("参与者与主持方式", style = MaterialTheme.typography.titleMedium)
                FdsCard {
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        for ((h, label) in listOf("ai" to "AI 主持", "user" to "由我主持（GM）")) {
                            TextButton(onClick = { change(p) { it.host = h } }) {
                                Text((if (p.host == h) "✓ " else "") + label,
                                    color = if (p.host == h) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Text(if (p.host == "user") "由您主持：AI 担任助手，负责规则、NPC、记账和事件建议，并提供剧情选项；回复分为【给主持人】和【给玩家】两部分，后者可直接转发。"
                        else "AI 主持：多人参与时，每回合等待所有玩家行动后结算。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val ps = Projects.parsePlayers(p.players)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("玩家：" + (if (ps.isEmpty()) "仅本人" else ps.size.toString() + " 人"),
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = { editing = "players"; editText = p.players }) { Text("编辑玩家表") }
                    }
                    for (pl in ps) {
                        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(pl.name + (if (pl.role.isNotBlank()) " · " + pl.role else ""), style = MaterialTheme.typography.bodyMedium)
                                if (pl.note.isNotBlank()) Text(pl.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { editing = "private:" + pl.name; editText = p.privates[pl.name] ?: "" }) {
                                Text(if (p.privates[pl.name].isNullOrBlank()) "独有信息" else "独有信息（已填写）")
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("行动提交位置：" + p.group.ifBlank { "未设置（手动粘贴）" }, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = { editing = "group"; editText = p.group }) { Text("设置") }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("秘密（仅主持人可见）：" + (if (p.secrets.isBlank()) "无" else p.secrets.length.toString() + " 字"),
                            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = { editing = "secrets"; editText = p.secrets }) { Text(if (p.secrets.isBlank()) "编写" else "查看 / 编辑") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        TextButton(enabled = canAsk, onClick = { onAsk(Projects.prepPrompt(p)) }) { Text("准备下一场") }
                        TextButton(enabled = canAsk, onClick = { onAsk(Projects.reportPrompt(p)) }) { Text("生成玩家战报") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        if (p.group.isNotBlank()) TextButton(enabled = canAsk, onClick = { onAsk(Projects.groupRoundPrompt(p)) }) { Text("读取群消息并结算") }
                        if (ps.isNotEmpty()) TextButton(enabled = canAsk, onClick = { onAsk(Projects.privatesPrompt(p)) }) { Text("生成玩家私信") }
                    }
                    OutlinedTextField(value = roundText, onValueChange = { roundText = it.take(4000) }, minLines = 2,
                        label = { Text("本回合玩家行动（可从群聊中粘贴）") }, modifier = Modifier.fillMaxWidth())
                    TextButton(enabled = canAsk && roundText.isNotBlank(), onClick = { onAsk(Projects.roundPrompt(p, roundText.trim())); roundText = "" }) { Text("结算本回合") }
                }
            }

            if (long) FdsCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("手动编辑", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    for ((k, label) in listOf("brief" to "简报", "next" to "下一步", "spec" to "设定", "state" to "状态")) {
                        TextButton(onClick = {
                            editing = k
                            editText = when (k) { "brief" -> p.brief; "next" -> p.next; "spec" -> p.spec; else -> p.state }
                        }) { Text(label) }
                    }
                }
                Text("自动推进", style = MaterialTheme.typography.titleSmall)
                Text("阶段完成后，AI 将按间隔自动继续；需要您决策时暂停等待。每日最多 10 次，夜间不执行。",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    for ((m, label) in listOf(0 to "关闭", 30 to "30 分钟", 120 to "2 小时", 720 to "12 小时")) {
                        TextButton(onClick = { change(p) { it.autoMinutes = m } }) {
                            Text((if (p.autoMinutes == m) "✓ " else "") + label,
                                color = if (p.autoMinutes == m) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Text("重大决策：提交 AI 议会讨论", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(value = councilText, onValueChange = { councilText = it.take(300) },
                    label = { Text("待决策事项，例如：主角势力是否在第 3 章解体") }, modifier = Modifier.fillMaxWidth())
                TextButton(enabled = canAsk && councilText.isNotBlank(), onClick = {
                    context.getSharedPreferences("fds_prefs", android.content.Context.MODE_PRIVATE).edit().putBoolean(app.fds.team.Council.PREF_ONCE, true).apply()
                    onAsk(Projects.councilPrompt(p, councilText.trim())); councilText = ""
                }) { Text("召开议会（仅本次，需接入两个以上 AI）") }
            }

            PopPanel(visible = editing.isNotEmpty(), onDismiss = { editing = "" }) {
                PanelTitle(when (editing) {
                    "title" -> "修改标题"; "goal" -> "修改目标"
                    "brief" -> "修改简报"; "next" -> "修改下一步"; "spec" -> "修改设定"; "state" -> "修改状态"
                    "players" -> "玩家表"; "secrets" -> "秘密（仅主持人）"; "group" -> "玩家行动提交位置"
                    else -> if (editing.startsWith("private:")) "仅「" + editing.removePrefix("private:") + "」可见的信息"
                        else if (editing.startsWith("step:")) "修改第 " + ((editing.removePrefix("step:").toIntOrNull() ?: 0) + 1) + " 步" else ""
                })
                if (editing.startsWith("step:")) Text("如需分阶段，请使用「阶段|内容」格式，例如「设计|绘制登录页」。执行者和状态可在步骤列表中切换。",
                    style = MaterialTheme.typography.bodySmall)
                if (editing == "group") Text("填写应用和群名，例如「QQ 群：推演组」。AI 仅读取，不发送；战报由您手动发送。该群使用您的账号。",
                    style = MaterialTheme.typography.bodySmall)
                if (editing.startsWith("private:")) Text("仅该玩家知晓的内容，例如角色所见所闻、密信、任务等。AI 仅写入该玩家的私信。",
                    style = MaterialTheme.typography.bodySmall)
                if (editing == "players") Text("每行一位，格式：名字|角色|备注，例如「阿明|社民党领袖|偏好激进路线」。留空表示仅您一人。",
                    style = MaterialTheme.typography.bodySmall)
                if (editing == "secrets") Text("填写隐藏剧情、底牌、各方真实意图等。AI 结算时会参考，但不会写入面向玩家的内容。请避免在玩家面前打开本页。",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = editText, onValueChange = { editText = it.take(Projects.SPEC_MAX) },
                    minLines = if (editing == "title" || editing.startsWith("step:")) 1 else 6, modifier = Modifier.fillMaxWidth())
                if (editing.startsWith("step:")) OutlinedTextField(value = editNote, onValueChange = { editNote = it.take(1000) }, minLines = 2,
                    label = { Text("结果 / 阻碍（可选）") }, modifier = Modifier.fillMaxWidth())
                Row {
                    TextButton(onClick = {
                        val key = editing; val step = editStep; editing = ""
                        if (key.startsWith("step:")) { if (step != null && editText.isNotBlank()) changeStep(p, key.removePrefix("step:").toIntOrNull() ?: -1, step) { _, s ->
                            val t = editText.trim()
                            val bar = t.indexOf('|')
                            if (bar in 1..8) { s.phase = t.substring(0, bar).trim(); s.title = t.substring(bar + 1).trim().take(200) }
                            else { s.phase = ""; s.title = t.take(200) }
                            s.note = editNote.trim()
                        } } else change(p) { now -> when (key) {
                            "title" -> now.title = editText.trim().take(40).ifEmpty { now.title }
                            "goal" -> now.goal = editText.trim().take(2000)
                            "brief" -> now.brief = editText.take(Projects.BRIEF_MAX)
                            "next" -> now.next = editText.take(500)
                            "spec" -> now.spec = editText
                            "state" -> now.state = editText.take(Projects.STATE_MAX)
                            "players" -> now.players = editText
                            "secrets" -> now.secrets = editText.take(Projects.STATE_MAX)
                            "group" -> now.group = editText.trim().take(60)
                            else -> if (key.startsWith("private:")) {
                                val who = key.removePrefix("private:")
                                if (editText.isBlank()) now.privates.remove(who) else now.privates[who] = editText.take(6000)
                            }
                        } }
                    }) { Text("保存") }
                    TextButton(onClick = { editing = "" }) { Text("取消") }
                }
            }

            Text("步骤（点击内容编辑，点击状态或执行者切换）", style = MaterialTheme.typography.titleMedium)
            FdsCard {
                for ((i, s) in p.steps.withIndex()) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text((i + 1).toString() + ". " + (if (s.phase.isNotBlank()) "〔" + s.phase + "〕" else "") + s.title + "  ✎", style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.fillMaxWidth().clickable {
                                editing = "step:$i"; editStep = s; editText = (if (s.phase.isNotBlank()) s.phase + "|" else "") + s.title; editNote = s.note
                            })
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = {
                                val to = Projects.STATUS[(Projects.STATUS.indexOf(s.status) + 1) % Projects.STATUS.size]
                                changeStep(p, i, s) { _, x -> x.status = to }
                            }) { Text("【" + (Projects.STATUS_LABEL[s.status] ?: s.status) + "】") }
                            TextButton(onClick = {
                                val order = Projects.WHO.keys.toList()
                                val to = order[(order.indexOf(s.who) + 1) % order.size]
                                changeStep(p, i, s) { _, x -> x.who = to }
                            }) { Text(Projects.WHO[s.who] ?: s.who) }
                            if (i > 0) TextButton(onClick = { changeStep(p, i, s) { now, x -> Projects.move(now.steps, now.steps.indexOf(x), -1) } }) { Text("↑") }
                            if (i < p.steps.size - 1) TextButton(onClick = { changeStep(p, i, s) { now, x -> Projects.move(now.steps, now.steps.indexOf(x), 1) } }) { Text("↓") }
                            TextButton(onClick = { changeStep(p, i, s) { now, x -> now.steps.remove(x) } }) { Text("删除") }
                        }
                        if (s.note.isNotBlank()) Text("结果/阻碍：" + s.note, style = MaterialTheme.typography.bodySmall)
                    }
                }
                OutlinedTextField(
                    value = stepText, onValueChange = { stepText = it },
                    label = { Text("添加步骤，例如：开发|ai: 制作登录页") }, modifier = Modifier.fillMaxWidth()
                )
                TextButton(enabled = stepText.isNotBlank(), onClick = {
                    val step = Projects.parseStep(stepText); stepText = ""; change(p) { it.steps.add(step) }
                }) { Text("添加步骤") }
            }

            if (p.decisions.isNotEmpty()) {
                Text("决策记录（变更内容与原因）", style = MaterialTheme.typography.titleMedium)
                FdsCard {
                    for (d in p.decisions.takeLast(12).reversed()) {
                        Text(fmt.format(Date(d.t)) + " · " + d.text, style = MaterialTheme.typography.bodyMedium)
                        if (d.why.isNotBlank()) Text("　原因：" + d.why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (p.log.isNotEmpty()) {
                Text("进展（" + p.log.size + " 条）", style = MaterialTheme.typography.titleMedium)
                FdsCard {
                    // 按天折叠：最近一天默认展开，其余点开看
                    val days = remember(refreshKey, p.id) { Projects.byDay(p.log) }
                    var openDays by remember(p.id) { mutableStateOf(setOf(days.firstOrNull()?.first ?: "")) }
                    val hm = remember { SimpleDateFormat("HH:mm", Locale.CHINA) }
                    for ((day, list) in days.take(30)) {
                        val isOpen = day in openDays
                        Row(Modifier.fillMaxWidth().clickable { openDays = if (isOpen) openDays - day else openDays + day }, verticalAlignment = Alignment.CenterVertically) {
                            Text(day + " · " + list.size + " 条", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            Text(if (isOpen) "▴" else "▾", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (isOpen) for (e in list) SelectionContainer { Text(hm.format(Date(e.t)) + " · " + e.text, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            if (long) {
                FdsCard {
                    Row(Modifier.fillMaxWidth().clickable { showSpec = !showSpec }, verticalAlignment = Alignment.CenterVertically) {
                        Text("设定（" + p.spec.length + " 字）", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Text(if (showSpec) "收起" else "展开", color = MaterialTheme.colorScheme.primary)
                    }
                    if (showSpec) SelectionContainer { Text(p.spec.ifBlank { "（空）" }.take(6000), style = MaterialTheme.typography.bodySmall) }
                    Row(Modifier.fillMaxWidth().clickable { showState = !showState }, verticalAlignment = Alignment.CenterVertically) {
                        Text("状态（" + p.state.length + " 字）", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Text(if (showState) "收起" else "展开", color = MaterialTheme.colorScheme.primary)
                    }
                    if (showState) SelectionContainer { Text(p.state.ifBlank { "（空）" }.take(6000), style = MaterialTheme.typography.bodySmall) }
                }
                Text("存档", style = MaterialTheme.typography.titleMedium)
                FdsCard {
                    val saves = remember(refreshKey) { Projects.saves(context, p) }
                    if (saves.isEmpty()) Text("暂无存档。可在关键节点或发布新版本前创建存档，用于恢复或建立分支。", style = MaterialTheme.typography.bodySmall)
                    for (s in saves.takeLast(10).reversed()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(s.label, style = MaterialTheme.typography.bodyMedium)
                                Text(fmt.format(Date(s.t)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = { synchronized(Projects) { Projects.find(context, p.id)?.takeIf { it.id == p.id }?.let { Projects.loadSnapshot(context, it, s.label) } }; refresh() }) { Text("恢复至此") }
                            TextButton(onClick = { Projects.fork(context, p, s.label, p.title + "·" + s.label)?.let { openId = it.id }; refresh() }) { Text("建立分支") }
                        }
                    }
                    TextButton(onClick = { Projects.find(context, p.id)?.takeIf { it.id == p.id }?.let { Projects.saveSnapshot(context, it, "手动存档" + (saves.size + 1)) }; refresh() }) { Text("创建存档") }
                }
            }
            if (p.notes.isNotBlank()) {
                Text("备注", style = MaterialTheme.typography.titleMedium)
                SelectionContainer { Text(p.notes, style = MaterialTheme.typography.bodySmall) }
            }
            Text("分享为模板", style = MaterialTheme.typography.titleMedium)
            Text("仅包含目标、设定、步骤、空白的状态结构和主持方式，不含进展、决策、玩家及其信息。复制后发送给他人，对方可在「项目」中选择「从模板导入」。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row {
                TextButton(onClick = { sheet = Projects.exportTemplate(p, false) }) { Text(if (copied) "已复制" else "复制模板") }
                if (p.secrets.isNotBlank()) TextButton(onClick = { sheet = Projects.exportTemplate(p, true) }) { Text("复制模板（含秘密）") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(onClick = { val to = !p.pinned; Projects.edit(context, p, touch = false) { it.pinned = to }; refresh() }) { Text(if (p.pinned) "取消置顶" else "置顶") }
                TextButton(onClick = {
                    val to = !p.archived; Projects.edit(context, p, touch = false) { it.archived = to }
                    if (to) openId = null
                    refresh()
                }) { Text(if (p.archived) "取消归档" else "归档（内容保留）") }
            }
            if (!askDelete) TextButton(onClick = { askDelete = true }) { Text("删除这个项目") }
            else Row {
                Text("确认删除？存档和素材将一并删除。", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { Projects.delete(context, p); openId = null; askDelete = false; refresh() }) { Text("删除") }
                TextButton(onClick = { askDelete = false }) { Text("取消") }
            }
        }
    }
}
