package app.fds

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.tools.device.StepList
import app.fds.tools.device.TaskStepsTool
import java.util.Calendar

/** 问候：头像、名字，和今天做了多少事。数字来自记录，没有就直说。 */
@Composable
internal fun ActGreeting(log: ActivityLog, tick: Int) {
    val c = LocalContext.current; val s = LocalSkin.current
    if (!Avatar.on(c)) return
    val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val today by androidx.compose.runtime.produceState<Pair<Int, Int>?>(null, tick) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { try { val now = System.currentTimeMillis()
            RecordFeed.today(RecordFeed.tasks(log.readAll(), now), now).size to RecordFeed.today(RecordFeed.blocked(app.fds.relay.GateLog.list(c)), now).size } catch (e: Exception) { null } }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        RoleAvatar(Characters.activeId(remember { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }), PersonaStore.shown, 52, Avatar.mood(hour, false))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(Avatar.greeting(hour) + "，我是" + PersonaStore.shown.let { if (it.firstOrNull()?.code?.let { ch -> ch < 128 } == true) " $it" else it }, style = Type.strong)
            Text(today?.let { (n, k) -> (if (n == 0) "今天还没有任务" else "今天做了 $n 个任务") + (if (k > 0) "，拦下 $k 次操作" else "") } ?: " ", style = Type.small, color = Color(s.muted))
        }
    }
}

/** 当前智能体只能聊天时先说清楚，免得任务交代下去才被拒绝。 */
@Composable
internal fun ChatOnlyNotice(tick: Int) {
    val c = LocalContext.current; var open by remember { mutableStateOf(false) }
    val id = Characters.activeId(remember { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }); val subject = Principals.localId(id)
    val level = remember(tick, open, id) { CageAccess.effective(c, subject) }
    if (level == Level.CHAT) SkinCard { SkinLink("这个智能体只能聊天", "C 级「仅对话」，交给它的任务会被拒绝", "调整权限", first = true, waiting = true) { open = true } }
    if (open) PrincipalPage(Principals.Principal(subject, Characters.nameOf(c, id), false)) { open = false }
}

/** 写任务的卡片，下面四个常用开头。 */
@Composable
internal fun ActInput(goal: String, ready: Boolean, onGoal: (String) -> Unit, attach: Attachments, onBench: () -> Unit, onModel: () -> Unit, onRun: () -> Unit) {
    val s = LocalSkin.current; var menu by remember { mutableStateOf(false) }
    SkinCard { Column(Modifier.padding(start = 16.dp, end = 14.dp, top = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // 写长了字号降一档，免得一屏只看得到几行
        PlainField(goal, "要完成什么任务？", Modifier.fillMaxWidth().heightIn(min = 56.dp), if (goal.length > 40) Type.body else Type.strong.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal), Color(s.ink), Color(s.muted), 8, onGoal)
        AttachChips(attach)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box { Box(Modifier.size(44.dp).clip(CircleShape).background(Color(s.bg)).clickable(role = Role.Button) { menu = true }, contentAlignment = Alignment.Center) { GlyphIcon(Glyph.plus, s.ink, 22, "添加附件") }; AttachMenu(attach, menu) { menu = false } }
            Text("专注台", Modifier.clip(RoundedCornerShape(22.dp)).background(Color(s.bg)).clickable(role = Role.Button, onClick = onBench).heightIn(min = 44.dp).wrapContentHeight().padding(horizontal = 16.dp), style = Type.small, maxLines = 1)
            Spacer(Modifier.weight(1f))
            if (!ready) Text("先配置 AI", Modifier.clip(RoundedCornerShape(24.dp)).background(Color(s.tone.send)).clickable(role = Role.Button, onClick = onModel).heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 18.dp),
                style = Type.bodyStrong, color = Color.White, maxLines = 1)
            else { val on = goal.isNotBlank() || attach.files.isNotEmpty()
                Box(Modifier.size(48.dp).clip(CircleShape).background(Color(if (on) s.tone.send else s.selected)).clickable(on, role = Role.Button, onClick = onRun), contentAlignment = Alignment.Center) {
                    GlyphIcon(Glyph.act, if (on) -1 else s.mutedOnSelected, 22, "开始任务") } }
        }
    } }
    if (goal.isBlank() && ready) IconTiles(Workbench.QUICK.mapIndexed { i, (label, text) -> Triple(listOf(Glyph.app, Glyph.image, Glyph.folder, Glyph.globe)[i], label, { onGoal(text) }) })
}

/** 正在执行：进度图形、步骤、终端。停止固定在底栏上方，见 StopBar。进度只在 AI 列了步骤清单时才有，不编造。 */
@Composable
internal fun ActRunning(task: String, toolNames: Map<String, String>, onBench: (() -> Unit)?, onDetail: () -> Unit, onTerminal: () -> Unit) {
    val c = LocalContext.current; val s = LocalSkin.current
    val prefs = remember { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var steps by remember { mutableStateOf(StepList.fromJson(prefs.getString(TaskStepsTool.KEY, null))) }
    var sec by remember { mutableStateOf(0L) }
    var held by remember { mutableStateOf(HeldApprovals.requests.waiting(HeldApprovals.TASK)) }
    LaunchedEffect(Unit) {
        while (true) {
            held = HeldApprovals.requests.waiting(HeldApprovals.TASK)
            steps = StepList.fromJson(prefs.getString(TaskStepsTool.KEY, null))
            sec = AiTerminal.runStart.let { if (it > 0) (System.currentTimeMillis() - it) / 1000 else 0L }
            kotlinx.coroutines.delay(1000)
        }
    }
    val role = Characters.activeId(prefs); val done = steps.count { it.state == "done" }; val level = CageAccess.effective(c, Principals.localId(role))
    ProgressStage(steps.map { when (it.state) { "done" -> 1; "doing" -> 2; "fail" -> 3; else -> 0 } }, if (steps.isEmpty()) "正在运行" else "进度：${steps.size} 步里完成了 $done 步") {
        if (steps.isNotEmpty()) { Text("$done / ${steps.size}", style = Type.title); Spacer(Modifier.height(4.dp)) }
        Text(task.ifBlank { "正在执行" }.lineSequence().first().take(80), style = Type.strong, textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = if (steps.isEmpty()) 3 else 2, overflow = TextOverflow.Ellipsis)
        Text("运行中" + (if (sec > 0) " · " + LogTasks.duration(sec) else ""), Modifier.padding(top = 4.dp, bottom = 10.dp), style = Type.small.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = Color(s.running))
        Row(Modifier.clip(RoundedCornerShape(14.dp)).background(Color(s.selected)).padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LevelIcon(level, s.primary, 14); Text(PersonaStore.shown + " · " + CageAccess.code(level) + " 级", style = Type.small, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    held?.let { h -> SkinCard { SkinLink("等你确认", HeldApprovals.title(h), first = true, waiting = true) { HeldApprovals.open(c, h) } } }
    SkinCard {
        if (steps.isNotEmpty()) Spacer(Modifier.height(6.dp))
        for (x in steps) Row(Modifier.fillMaxWidth().background(if (x.state == "doing") Color(s.tone.soft) else Color.Transparent).heightIn(min = 46.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StepMark(x.state)
            Text(x.text + (if (x.state == "fail" && x.note.isNotEmpty()) "（" + x.note + "）" else ""), Modifier.weight(1f), style = if (x.state == "doing") Type.bodyStrong else Type.body,
                color = Color(if (x.state == "todo") s.muted else if (x.state == "fail") s.blocked else s.ink))
            Text(when (x.state) { "done" -> if (x.took >= 0) LogTasks.duration(maxOf(1, x.took)) else "完成"; "doing" -> "进行中"; "fail" -> "失败"; else -> "待执行" },
                style = if (x.state == "doing") Type.small.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold) else Type.small, color = Color(if (x.state == "doing") s.primary else if (x.state == "fail") s.blocked else s.muted), maxLines = 1)
        }
        if (steps.isNotEmpty()) { Spacer(Modifier.height(6.dp)); SkinLine() }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            LiveStatusLine(toolNames)
            ThoughtTimeline()
            if (onBench != null) BenchPreview(true)
        }
    }
    MiniTerminal(onTerminal)
    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (onBench != null) PlainTile("专注台", Modifier.weight(1f), onBench)
        PlainTile("详情", Modifier.weight(1f), onDetail)
    }
}

/** 任务执行时固定在底栏上方：不管页面多长、滚到哪里都点得到。 */
@Composable
internal fun StopBar(onStop: () -> Unit) {
    val s = LocalSkin.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp).clip(Round.button).background(Color(s.flag.badBg)).clickable(role = Role.Button, onClick = onStop).heightIn(min = 48.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
        Box(Modifier.size(11.dp).background(Color(s.blocked))); Text("停止任务", style = Type.bodyStrong, color = Color(s.blocked), maxLines = 1)
    }
}

/** 卡片样子的一行按钮。 */
@Composable
internal fun PlainTile(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) =
    TileBox(modifier.fillMaxHeight().heightIn(min = 50.dp), onClick = onClick) { Text(label, style = Type.bodyStrong, maxLines = 1) }

@Composable
private fun StepMark(state: String) {
    val s = LocalSkin.current
    Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
        when (state) {
            "done" -> GlyphIcon(Glyph.check, s.running, 18, "完成")
            "doing" -> Box(Modifier.size(11.dp).background(Color(s.flag.live)))
            "fail" -> GlyphIcon(Glyph.close, s.blocked, 18, "失败")
            else -> Box(Modifier.size(9.dp).border(1.5.dp, Color(s.muted)))
        }
    }
}

/** 行动页上的终端预览：最近几行，点开看全部。 */
@Composable
internal fun MiniTerminal(onOpen: () -> Unit) {
    // 一步操作记三行，先合成一条再取最近 6 条
    fun recent() = terminalSteps(AiTerminal.all().takeLast(40)).takeLast(6)
    var lines by remember { mutableStateOf(recent()) }
    LaunchedEffect(Unit) {
        var v = -1
        while (true) { if (AiTerminal.version != v) { v = AiTerminal.version; lines = recent() }; kotlinx.coroutines.delay(400) }
    }
    val s = LocalSkin.current; val shape = Round.card
    Column(Modifier.fillMaxWidth().clip(shape).background(TermLook.bg()).border(1.dp, TermLook.edge(s), shape).clickable(role = Role.Button, onClickLabel = "展开终端", onClick = onOpen)
        .padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("终端", Modifier.weight(1f), style = Type.small.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = TermLook.ink)
            Text("展开", style = Type.small, color = TermLook.ask)
        }
        for (l in lines) TermStepLine(l, short = true)
        TermCursor(true)
    }
}

/** 卡片里的小按钮。 */
@Composable
internal fun SmallAction(label: String, danger: Boolean = false, onClick: () -> Unit) {
    val s = LocalSkin.current; val shape = Round.button
    Box(Modifier.heightIn(min = 44.dp).clip(shape).background(Color(if (danger) s.flag.badBg else s.tone.soft)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
        Text(label, style = Type.small.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = Color(if (danger) s.blocked else s.primary), maxLines = 1)
    }
}
