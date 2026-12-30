package app.fds

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** 群聊里轮流发言：一个智能体说完再轮下一个（同一时间只有一个在动手，互不干扰）。 */
object GroupRun {
    @Volatile var busy: String? = null   // 正在说话的群 id
    @Volatile var speaking: String = ""  // 正在说话的智能体 id
    @Volatile private var stopped = false
    private val queue = ArrayDeque<String>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** 1.9.204：中途停下——清掉排队的，正在说的那个也停。 */
    fun stop(app: FdsApp) {
        stopped = true
        synchronized(queue) { queue.clear() }
        try { app.runner.cancel() } catch (e: Throwable) { }
    }

    fun send(app: FdsApp, g: Groups.Group, text: String) {
        if (busy != null || app.runner.running) return
        Groups.add(app, g.id, Groups.Msg(System.currentTimeMillis(), "user", text))
        val names = g.members.associateWith { Characters.nameOf(app, it) }
        synchronized(queue) { queue.clear(); queue.addAll(Groups.responders(text, g.members, names)) }
        val prefs = app.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val back = Characters.activeId(prefs)
        busy = g.id; stopped = false
        var turns = 0
        fun finish() { busy = null; speaking = ""; main.post { Characters.switch(app, back) } }
        fun next() {
            val id = synchronized(queue) { queue.removeFirstOrNull() }
            if (id == null || stopped || turns >= Groups.MAX_TURNS) { finish(); return }
            turns++
            main.post {
                // 成员已被删除：不能让默认智能体顶替它说话
                if (id !in Characters.ids(prefs)) {
                    Groups.add(app, g.id, Groups.Msg(System.currentTimeMillis(), id, "该智能体已被删除，未执行。请在群设置中更换成员或主持。"))
                    main.postDelayed({ next() }, 300); return@post
                }
                if (!Characters.switch(app, id)) { finish(); return@post }
                speaking = id
                val task = Groups.prompt(g.name, Groups.messages(app, g.id), names, id)
                val ok = app.runner.start(task, onEvent = { }, onDone = { ans ->
                    Groups.add(app, g.id, Groups.Msg(System.currentTimeMillis(), id, if (stopped) ans + "\n（已停止）" else ans))
                    if (!stopped) synchronized(queue) { queue.addAll(Groups.relayed(ans, g.members, names, id, queue)) }
                    main.postDelayed({ next() }, 300)
                })
                if (!ok) finish()
            }
        }
        next()
    }
}

@Composable
fun GroupChatPage(groupId: String, onBack: () -> Unit) {
    val c = LocalContext.current
    val app = c.applicationContext as FdsApp
    var ver by remember { mutableStateOf(0) }
    val g = remember(groupId, ver) { Groups.byId(c, groupId) } ?: run { onBack(); return }
    val names = remember(groupId, ver) { g.members.associateWith { Characters.nameOf(c, it) } }
    var msgs by remember { mutableStateOf(Groups.messages(c, groupId)) }
    var busy by remember { mutableStateOf(GroupRun.busy) }
    var speaking by remember { mutableStateOf("") }
    var settings by remember { mutableStateOf(false) }
    LaunchedEffect(groupId) {
        while (true) {
            val m = Groups.messages(c, groupId)
            if (m != msgs) msgs = m
            busy = GroupRun.busy; speaking = GroupRun.speaking
            kotlinx.coroutines.delay(700)
        }
    }
    val list = rememberLazyListState()
    LaunchedEffect(msgs.lastOrNull(), speaking) { if (msgs.isNotEmpty()) list.animateScrollToItem(msgs.size - 1 + (if (busy != null) 1 else 0)) }
    var text by remember { mutableStateOf("") }
    val mine = busy == groupId
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹", style = MaterialTheme.typography.headlineSmall) }
            AgentDot(g.name, 40, "group_" + g.id)
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text(g.name + "（" + g.members.size + "）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(if (mine) (names[speaking] ?: "智能体") + " 正在回答…" else "主持：" + (names[g.members.firstOrNull()] ?: ""),
                    style = MaterialTheme.typography.labelSmall, color = if (mine) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
            }
            TextButton(onClick = { settings = true }) { Text("⋯", style = MaterialTheme.typography.titleLarge) }
        }
        LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(msgs) { m ->
                val me = m.from == "user"
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (me) Arrangement.End else Arrangement.Start) {
                    if (!me) { RoleAvatar(m.from, names[m.from] ?: "?", 36); Spacer(Modifier.width(8.dp)) }
                    Column(horizontalAlignment = if (me) Alignment.End else Alignment.Start) {
                        if (!me) Text(names[m.from] ?: "已退群的智能体", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline)
                        Surface(shape = RoundedCornerShape(16.dp),
                            color = if (me) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.widthIn(max = 290.dp)) {
                            SelectionContainer { Text(m.text, modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                color = if (me) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
            if (mine) item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AgentDot(names[speaking] ?: "?", 36, speaking.ifEmpty { null })
                    Text("  " + (names[speaking] ?: "智能体") + " 正在回答…", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
                }
            }
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (id in g.members) AssistChip(onClick = { text = text + "@" + (names[id] ?: "") + " " }, label = { Text("@" + (names[id] ?: "")) })
            AssistChip(onClick = { text = text + "@所有人 " }, label = { Text("@所有人") })
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(text, { text = it }, modifier = Modifier.weight(1f), placeholder = { Text("输入消息，@ 成员指定回答") }, maxLines = 4)
            Spacer(Modifier.width(6.dp))
            if (mine) OutlinedButton(onClick = { GroupRun.stop(app) }) { Text("停止") }
            else Button(enabled = text.isNotBlank() && busy == null && !app.runner.running, onClick = {
                GroupRun.send(app, g, text.trim()); text = ""; busy = g.id
            }) { Text("发送") }
        }
    }
    if (settings) GroupSettings(g, enabled = !mine, onDone = { settings = false; ver++ })
}

/** 1.9.204：群设置——改名、加人、移出、换主持。至少留两个成员。 */
@Composable
private fun GroupSettings(g: Groups.Group, enabled: Boolean, onDone: () -> Unit) {
    val c = LocalContext.current
    val prefs = remember { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    val everyone = remember { Characters.ids(prefs) }
    var name by remember { mutableStateOf(g.name) }
    val members = remember { mutableStateListOf<String>().also { it.addAll(g.members) } }
    AlertDialog(properties = TypedDialog, onDismissRequest = onDone, title = { Text("群设置") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(name, { name = it.take(30) }, label = { Text("群名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("成员（点击「设为主持」更换主持人；未 @ 成员时由主持人回答）", style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
            for (id in (members + everyone).distinct()) Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(id in members, { on -> if (on) members.add(id) else if (members.size > 2) members.remove(id) })
                AgentDot(Characters.nameOf(c, id), 28, id)
                Text("  " + Characters.nameOf(c, id), modifier = Modifier.weight(1f))
                if (members.firstOrNull() == id) Text("主持", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                else if (id in members) TextButton(onClick = { members.remove(id); members.add(0, id) }) { Text("设为主持") }
            }
            if (!enabled) Text("正在回答时无法修改，请先点击「停止」", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        } },
        confirmButton = { TextButton(enabled = enabled && members.size >= 2, onClick = {
            Groups.update(c, g.copy(name = name.trim().ifBlank { g.name }, members = members.toList())); onDone()
        }) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDone) { Text("取消") } })
}
