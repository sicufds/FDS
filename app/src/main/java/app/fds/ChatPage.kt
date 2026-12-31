package app.fds

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.fds.tools.files.Inbox
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 对话页用的纯逻辑。 */
object ChatView {
    private val ATTACH = Regex("\\n（附件在收集箱（输入筐）：(.*?)。先用 inbox\\.read 读）$", RegexOption.DOT_MATCHES_ALL)

    fun attachNote(names: List<String>): String =
        if (names.isEmpty()) "" else "\n（附件在收集箱（输入筐）：" + names.joinToString("、") + "。先用 inbox.read 读）"

    /** 只发图没写字时的正文。 */
    const val PICTURES = "（发来图片）"
    private val PICTURE = setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic")
    fun onlyPictures(names: List<String>) = names.isNotEmpty() && names.all { it.substringAfterLast('.', "").lowercase() in PICTURE }

    fun isProactive(task: String) = task.startsWith("（") && task.contains("主动来找你")

    /** 1.9.11：“过程”那一行的字。 */
    fun processLabel(steps: Int, said: Int): String =
        "过程 · " + (if (steps > 0) "已完成 $steps 步" else "") + (if (steps > 0 && said > 0) "、" else "") + (if (said > 0) "共 $said 段" else "")

    /** 1.9.9：这句话带的附件里哪些是图片（收集箱里的文件名）。 */
    fun attachedImages(task: String): List<String> {
        val m = ATTACH.find(task) ?: return emptyList()
        return m.groupValues[1].split("、").map { it.trim() }.filter {
            it.substringAfterLast('.', "").lowercase() in PICTURE
        }
    }

    /** 1.8.18：头像下的小字。刚帮你干完活（30 分钟内、动过工具）就写“在等你回复”，别显示“在写日记”。 */
    fun headerStatus(running: Boolean, lastDidWork: Boolean, minutesSinceLast: Long?, life: String?): String = when {
        running -> "正在思考…"
        lastDidWork && minutesSinceLast != null && minutesSinceLast in 0..30 -> "等待您的回复"
        life != null -> life
        else -> "上下文持续保留"
    }

    /** 用户那一侧显示什么：系统交代的长任务只显示一句，附件显示成 📎，太长的截断。shown：已经直接显示出来的图片，不再写文件名。 */
    fun userText(task: String, shown: Set<String> = emptySet()): String {
        if (handed(task)) return "（移交的任务：" + task.lineSequence().first().replace(Regex("【[^】]*】"), "").trim().take(40) + "…）"
        val m = ATTACH.find(task)
        if (m == null) return task
        val said = task.substring(0, m.range.first).let { if (shown.isNotEmpty() && it == PICTURES) "" else it }
        val rest = m.groupValues[1].split("、").filter { it.trim() !in shown }
        return listOf(said, if (rest.isEmpty()) "" else "📎 " + rest.joinToString("、") { it.substringAfter('_') }).filter { it.isNotEmpty() }.joinToString("\n")
    }

    /** FDS 自己交代的任务，开头都是固定的几种。用户自己写的「【设计要求】…」不算，要原样显示。 */
    private val HANDED = listOf("断点恢复", "任务接力", "回来接着做", "延时继续", "群聊「", "FDS 体检", "FDS 执行结果", "新手授权向导", "开发者授权向导", "工作流", "接管对话", "定时任务", "试】", "AI 出门玩")
    fun handed(task: String): Boolean = task.startsWith("【") && HANDED.any { task.startsWith("【$it") }
}

/**
 * 对话页：像聊天软件一样，上下文一直在；她主动来找你的话也在这里。
 * 也能从这里交代事情，但工作台才是主要干活的地方（做事方式、进度、项目都在那）。
 */
@Composable
internal fun ChatPage(
    running: Boolean, lastTask: String, answer: String, canSend: Boolean,
    /** 已开始返回 null；没开始返回原因。 */
    onSend: (String) -> String?, onStop: () -> Unit, onOpenWork: () -> Unit,
    navSpace: androidx.compose.ui.unit.Dp = 0.dp,
    onBack: (() -> Unit)? = null
) {
    // 键盘弹出来时：底部导航栏那一截已经留过空了，只再往上推键盘比它高出来的那部分，输入栏刚好贴在键盘上面
    val density = androidx.compose.ui.platform.LocalDensity.current
    val imeBottom = WindowInsets.ime.getBottom(density)
    // 1.9.11：有的手机系统已经把窗口缩短了（给键盘让位），再加一整个键盘高度就会顶得太高。
    // 记住键盘没弹出时窗口有多高，系统已经让出来的部分不再重复加。
    // 量的是 FDS 自己的界面（外层窗口不会变高矮，量它没用）
    val hostView = androidx.compose.ui.platform.LocalView.current
    var baseH by remember { mutableStateOf(0) }
    var curH by remember { mutableStateOf(hostView.height) }
    androidx.compose.runtime.DisposableEffect(hostView) {
        val l = android.view.View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> curH = v.height }
        hostView.addOnLayoutChangeListener(l)
        onDispose { hostView.removeOnLayoutChangeListener(l) }
    }
    // 1.9.34：不再运行时切换 softInputMode（切页时旧页面还原会把设置改回去，系统又整体上推 + 这里再抬 = 顶到半屏）。
    // 现在清单里固定 adjustNothing，键盘让位由外层 imePadding 统一管，这里不再自己抬。
    if (imeBottom == 0 && curH > 0 && curH != baseH) baseH = curH
    val shrunk = if (baseH > 0) (baseH - curH).coerceAtLeast(0) else 0
    // 1.9.15：窗口改成不自动让位（adjustNothing），系统不再整体上推，只靠这里抬输入栏
    // 1.9.30：对话页已经是 adjustNothing，系统不会再缩窗口；不再拿「窗口变矮了多少」去扣（第二次弹键盘时这个数会算错，把输入栏顶错位置）
    val lift = 0.dp
    val c = LocalContext.current
    val fa = c.applicationContext as FdsApp
    var ver by remember { mutableStateOf(-1) }
    LaunchedEffect(Unit) {
        while (true) { if (fa.conversation.version != ver) ver = fa.conversation.version; kotlinx.coroutines.delay(700) }
    }
    val turns = remember(ver) { fa.conversation.view() }
    val name = PersonaStore.shown
    // 1.9.85：没发出去的字自动存着，切去别的页面、关掉 App 回来都还在
    val draftPrefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("fds_prefs", android.content.Context.MODE_PRIVATE)
    // 每个智能体各存各的，给这个写的不会跑到另一个的输入框里
    val draftKey = Characters.activeId(draftPrefs).let { if (it == Characters.DEFAULT_ID) "chat_draft" else "chat_draft_$it" }
    var text by remember(draftKey) { mutableStateOf(draftPrefs.getString(draftKey, "") ?: "") }
    val attach = remember { Attachments() }
    var menu by remember { mutableStateOf(false) }
    var askNew by remember { mutableStateOf(false) }
    var permissionRole by remember { mutableStateOf<String?>(null) }
    permissionRole?.let { id ->
        PrincipalPage(Principals.Principal(Principals.localId(id), Characters.nameOf(c, id), false)) { permissionRole = null }
    }
    // 1.9.104：你发的话马上显示。以前靠「最后一条和这句不一样」判断在等回复：
    // 连发两次同样的话、或任务还没真正开始时，气泡要等回复到了才一起出来。现在按「发送时有几条」来判断。
    var sentCount by remember { mutableStateOf(-1) }
    var sentText by remember { mutableStateOf("") }
    var sawRun by remember { mutableStateOf(false) }
    LaunchedEffect(running) { if (running) sawRun = true }
    val mine = sentCount >= 0 && turns.size <= sentCount && (running || !sawRun)
    var refused by remember(draftKey) { mutableStateOf("") }
    /** 任务真的开始了才返回 true；没开始就把原因留在输入框上面，写的内容不动。 */
    val send: (String) -> Boolean = { m ->
        val why = onSend(m); refused = why.orEmpty()
        if (why == null) { sentCount = turns.size; sentText = m; sawRun = false }
        why == null
    }
    val pending = mine || (running && lastTask.isNotBlank() && turns.lastOrNull()?.task != lastTask)
    val pendingText = if (mine) sentText else lastTask
    val failed = !running && lastTask.isNotBlank() && turns.lastOrNull()?.task != lastTask &&
        (answer.startsWith("连接 AI 失败") || answer.startsWith("发生错误") || answer.startsWith("已停止") || answer.startsWith("已取消"))
    val list = rememberLazyListState()
    LaunchedEffect(turns.size, pending, failed) {
        kotlinx.coroutines.delay(60)
        val n = list.layoutInfo.totalItemsCount
        if (n > 0) list.animateScrollToItem(n - 1)
    }
    val fmt = remember { SimpleDateFormat("M月d日 HH:mm", Locale.CHINA) }
    val toolNames = remember { try { fa.core.registry.descriptors().associate { it.id to it.name } } catch (e: Throwable) { emptyMap() } }

    Column(Modifier.fillMaxSize()) {
        // 顶上：是和谁在聊，去工作台，新对话
        val status = remember(ver, running) {
            val now = System.currentTimeMillis()
            val last = turns.lastOrNull()
            val life: String? = null   // 1.9.193：陪伴去掉了
            ChatView.headerStatus(running, last != null && last.actions.isNotEmpty(), last?.let { (now - it.timeMs) / 60_000L }, life)
        }
        val sk = LocalSkin.current
        val roleId = Characters.activeId(draftPrefs)
        val level = remember(ver, permissionRole, roleId) { CageAccess.effective(c, Principals.localId(roleId)) }
        var headMenu by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().padding(start = if (onBack != null) 8.dp else 20.dp, end = 10.dp, top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconTap(Glyph.back, "返回", onClick = onBack)
            RoleAvatar(roleId, name, 44, if (running) "working" else "idle")
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(name, style = Type.strong, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(status, style = Type.small.copy(fontWeight = if (running) FontWeight.SemiBold else FontWeight.Normal), color = Color(if (running) sk.running else sk.muted), maxLines = 1)
            }
            // 级别就是权限入口
            Row(Modifier.heightIn(min = 44.dp).clip(Round.button).background(Color(sk.selected)).clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "调整权限") { permissionRole = roleId }
                .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                LevelIcon(level, size = 18); Text(CageAccess.code(level) + " 级", style = Type.small)
            }
            Box {
                IconTap(Glyph.more, "更多") { headMenu = true }
                DropdownMenu(headMenu, { headMenu = false }) {
                    DropdownMenuItem(text = { Text("在行动页查看") }, onClick = { headMenu = false; onOpenWork() })
                    DropdownMenuItem(text = { Text("新对话") }, enabled = !running && turns.isNotEmpty(), onClick = { headMenu = false; askNew = true })
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (turns.isEmpty() && !pending && !failed) {
                Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    RoleAvatar(Characters.activeId(draftPrefs), name, 72, "happy")
                    Spacer(Modifier.height(14.dp))
                    Text("您好，我是 $name", style = Type.block)
                    Spacer(Modifier.height(6.dp))
                    // 1.9.190：去掉预设快捷句（和行动页一致：能说的都在输入框里说）；陪伴关着时不用聊天口吻
                    val compOn = remember { OptionalFeatures.isOn(c, "companion") }
                    val chatOnly = level == app.fds.core.cage.CageNetworkPolicy.Level.CHAT
                    Text(if (chatOnly) "当前为 C 级「仅对话」：可对话，并在隔离环境中运行代码，无法访问手机和文件。\n如需查询资料或操作手机，请先调整权限。"
                        else if (compOn) "可在此对话或处理简单事项，较复杂的任务请前往「行动」页。"
                        else "可直接说明任务：修改手机文件、查询资料、整理表格、操作手机等。\n执行过程全程可见，文件改动可撤回。",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    if (chatOnly) { Spacer(Modifier.height(14.dp)); SkinButton("调整权限", filled = false) { permissionRole = roleId } }
                }
            } else LazyColumn(state = list, modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item { Spacer(Modifier.height(4.dp)) }
                items(turns.size) { i ->
                    val t = turns[i]
                    val prev = turns.getOrNull(i - 1)
                    if (prev == null || t.timeMs - prev.timeMs > 30 * 60_000L) {
                        Text(fmt.format(Date(t.timeMs)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val result = app.fds.plugin.PluginAi.isNote(t.task); val proactive = result || ChatView.isProactive(t.task)
                        if (!proactive) UserBubble(t.task)
                        AiBubble(name, if (result) "插件结果" else if (proactive) "主动发起" else "") {
                            // 1.9.15：最后一条回答上面留着时间线（她边做边汇报的话），点一下收起
                            val tl = if (i == turns.size - 1 && !running) (try { TaskConsole.thoughts(t.task) } catch (e: Throwable) { emptyList() }) else emptyList()
                            if (tl.isNotEmpty()) {
                                var tOpen by remember(t.timeMs) { mutableStateOf(true) }
                                Text("执行步骤 · ${tl.size} 步 " + (if (tOpen) "▴" else "›"), style = Type.small,
                                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { tOpen = !tOpen }.padding(vertical = 6.dp))
                                if (tOpen) Column(Modifier.padding(start = 4.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    for (s in tl) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) { GlyphIcon(Glyph.check, LocalSkin.current.muted, 16); Text(s.removePrefix(app.fds.core.ai.AgentLoop.THOUGHT).take(80), style = Type.small, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                }
                            }
                            SelectionContainer { Column { AnswerText(PersonaGuard.fix(t.answer), 14) } }
                            if (t.failed && i == turns.size - 1 && !running) SmallAction("重新发送") { send(t.task) }
                            if (i == turns.size - 1 && !running) SeePage(c, roleId)
                            // 没动过手的回答不会有改动
                            if (i == turns.size - 1 && !running && t.actions.isNotEmpty()) TaskChangesCard(prev?.timeMs ?: 0L, t.timeMs + 60_000L, Principals.localId(roleId))
                            // 1.9.209：满意的回答存成范例，换了哪家 AI 都照这个风格
                            if (!proactive && !t.failed && t.answer.isNotBlank()) {
                                val exCtx = androidx.compose.ui.platform.LocalContext.current
                                val exAgent = remember { Characters.activeId(exCtx.getSharedPreferences("fds_prefs", android.content.Context.MODE_PRIVATE)) }
                                val q = ChatView.userText(t.task)
                                if (i == turns.lastIndex && !running && AgentModel.local(Characters.providerOf(exCtx, exAgent))) {
                                    androidx.compose.runtime.key(exAgent, t.timeMs) { ConsultAction(exAgent, q, t.answer) }
                                }
                                var saved by remember(t.timeMs) { mutableStateOf(Examples.has(exCtx, exAgent, q, t.answer)) }
                                Text(if (saved) "已存为范例" else "存为范例", style = MaterialTheme.typography.labelSmall,
                                    color = if (saved) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.clickable {
                                        if (!saved) { if (Examples.add(exCtx, exAgent, q, t.answer)) saved = true else done(exCtx, Examples.FULL) }
                                        else { Examples.all(exCtx, exAgent).filter { it.q == q.take(Examples.MAX_Q) && it.a == t.answer.take(Examples.MAX_A) }.forEach { Examples.remove(exCtx, exAgent, it.time) }; saved = false }
                                    }.heightIn(min = 44.dp).wrapContentHeight().padding(end = 12.dp))
                            }
                            if (t.actions.isNotEmpty()) {
                                // 1.9.11：像 Claude 那样的“过程”：她中途说的话 + 做的每一步，收起来只留最后的回答
                                var open by remember(t.timeMs) { mutableStateOf(false) }
                                val steps = t.actions.count { !it.startsWith(app.fds.core.ai.AgentLoop.THOUGHT) }
                                Text(ChatView.processLabel(steps, t.actions.size - steps) + " " + (if (open) "▴" else "›"), style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { open = !open }.heightIn(min = 44.dp).wrapContentHeight().padding(end = 12.dp))
                                if (open) Column(Modifier.padding(start = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    var n = 0
                                    for (a in t.actions) {
                                        if (a.startsWith(app.fds.core.ai.AgentLoop.THOUGHT)) {
                                            Text("“" + a.removePrefix(app.fds.core.ai.AgentLoop.THOUGHT) + "”", style = MaterialTheme.typography.bodySmall,
                                                fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f))
                                        } else {
                                            n++
                                            Text(n.toString() + ". " + a.take(600), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (pending) item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        UserBubble(pendingText)
                        AiBubble(name, "") {
                            // 1.9.10：边想边出字——AI 正在写的回答直接显示在气泡里
                            var live by remember { mutableStateOf("") }
                            var said by remember { mutableStateOf(listOf<String>()) }
                            LaunchedEffect(Unit) {
                                while (true) {
                                    val p = try { TaskConsole.snapshot().partial } catch (e: Throwable) { "" }
                                    if (p != live) live = p
                                    val th = try { TaskConsole.thoughts() } catch (e: Throwable) { emptyList() }
                                    if (th != said) said = th
                                    kotlinx.coroutines.delay(120)
                                }
                            }
                            // 1.9.12：她边做边汇报的话，一条条实时显示
                            if (said.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                                for ((k, s) in said.withIndex()) Text((if (k == said.size - 1 && live.isBlank()) "▸ " else "✓ ") + s,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (k == said.size - 1 && live.isBlank()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (live.isNotBlank()) {
                                AnswerText(PersonaGuard.fix(live), 14)
                                Row(verticalAlignment = Alignment.CenterVertically) { BreathingDot() }
                            } else {
                                Row(verticalAlignment = Alignment.CenterVertically) { BreathingDot(); Spacer(Modifier.width(8.dp)); Text("正在思考…", style = MaterialTheme.typography.bodyMedium) }
                                LiveStatusLine(toolNames)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SmallAction("停止", onClick = onStop)
                                SmallAction("查看进度", onClick = onOpenWork)
                                SeePage(c, roleId)
                            }
                        }
                    }
                }
                if (failed) item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        UserBubble(lastTask)
                        AiBubble(name, "") { Text(answer.take(300), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
                    }
                }
                if (!running) item { UpgradeHintCard(Principals.localId(Characters.activeId(draftPrefs))) }
                item { Spacer(Modifier.height(8.dp)) }
            }
        }
        // 底下：附件 + 输入栏
        Column(Modifier.fillMaxWidth().padding(bottom = lift).padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (refused.isNotEmpty() && !running) Text("未发送：$refused", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            AttachChips(attach)
            Row(Modifier.fillMaxWidth().clip(Round.card).background(Color(LocalSkin.current.card)).border(1.dp, Color(LocalSkin.current.outline), Round.card).padding(5.dp), verticalAlignment = Alignment.Bottom) {
                Box {
                    IconTap(Glyph.plus, "添加附件") { menu = true }
                    AttachMenu(attach, menu) { menu = false }
                }
                val sk = LocalSkin.current
                PlainField(text, "发消息给 $name", Modifier.weight(1f).align(Alignment.CenterVertically).padding(horizontal = 6.dp, vertical = 10.dp), Type.body, Color(sk.ink), Color(sk.muted), 5) {
                    text = it.take(4000); draftPrefs.edit().putString(draftKey, text).apply()
                }
                val can = running || (canSend && attach.busy.isEmpty() && (text.isNotBlank() || attach.files.isNotEmpty()))
                Box(Modifier.size(44.dp).clip(Round.button).background(Color(if (can) sk.primary else sk.selected)).clickable(enabled = can, role = androidx.compose.ui.semantics.Role.Button) {
                    if (running) onStop() else {
                        if (send(attach.with(text))) { text = ""; attach.files = emptyList(); attach.note = ""; draftPrefs.edit().remove(draftKey).apply() }
                    }
                }, contentAlignment = Alignment.Center) {
                    if (running) Box(Modifier.size(14.dp).background(Color(sk.onPrimary)).semantics { contentDescription = "停止" })
                    else GlyphIcon(Glyph.up, if (can) sk.onPrimary else sk.mutedOnSelected, 22, "发送")
                }
            }
            if (!canSend && !running) SkinText("未配置 AI，点击前往设置") { FdsNav.pending.value = "model" }
        }
    }

    if (askNew) AlertDialog(
        onDismissRequest = { askNew = false },
        title = { Text("开始新对话？") },
        text = { Text("当前聊天记录将清空，$name 不再保留本段上下文。对话内容将存入长期记忆，日记和共同记录不受影响。") },
        confirmButton = { TextButton(onClick = { askNew = false; try { fa.runner.newConversation() } catch (e: Throwable) { } }) { Text("新对话") } },
        dismissButton = { TextButton(onClick = { askNew = false }) { Text("取消") } }
    )
}

/** 用户的长消息先显示这么多字。 */
private const val FOLD = 400

@Composable
private fun UserBubble(task: String) {
    val pictures = sentPictures(task)
    val text = remember(task, pictures) { ChatView.userText(task, pictures.map { it.name }.toSet()) }
    var all by remember(text) { mutableStateOf(text.length <= FOLD) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = RoundedCornerShape(10.dp, 10.dp, 0.dp, 10.dp), modifier = Modifier.widthIn(max = 300.dp).padding(start = 40.dp)) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (pictures.isNotEmpty()) SentPictureRow(pictures)
                if (text.isNotEmpty()) SelectionContainer { Column {
                    Text(if (all) text else text.take(FOLD) + "…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    if (text.length > FOLD) Text(if (all) "收起" else "展开全文（${text.length} 字）", Modifier.clickable { all = !all }.heightIn(min = 44.dp).wrapContentHeight(),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                } }
            }
        }
    }
}

@Composable
private fun AiBubble(name: String, tag: String, content: @Composable ColumnScope.() -> Unit) {
    // 私聊：顶部已经有头像和名字，每条消息不再重复，给内容留出宽度
    Column(Modifier.fillMaxWidth()) {
        if (tag.isNotEmpty()) {
            Text(tag, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(3.dp))
        }
        Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(0.dp, 10.dp, 10.dp, 10.dp),
            border = BorderStroke(1.dp, Color(LocalSkin.current.cardEdge)), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
        }
    }
}

/** 它在内置浏览器里开着网页时，点一下就能看到，也能自己点、自己登录。 */
@Composable
private fun SeePage(c: android.content.Context, roleId: String) {
    val subject = Principals.localId(roleId); var on by remember(subject) { mutableStateOf(app.fds.browse.Browser.of(subject) != null) }
    LaunchedEffect(subject) { while (true) { on = app.fds.browse.Browser.of(subject) != null; kotlinx.coroutines.delay(700) } }
    if (on) SmallAction("查看网页") { c.startActivity(android.content.Intent(c, app.fds.browse.BrowserActivity::class.java).putExtra("page", subject)) }
}
