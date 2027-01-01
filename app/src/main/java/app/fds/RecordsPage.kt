package app.fds

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.fds.relay.GateLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 记录页的时间线：任务、文件改动、被拦截的操作按时间排在一起。纯逻辑，有测试。 */
internal object RecordFeed {
    enum class Kind { TASK, FILE, BLOCKED }
    /** group：文件改动的一组；start：任务在日志里的开始时间。 */
    class Item(val time: Long, val kind: Kind, val title: String, val note: String, val undone: Boolean = false, val entry: Int = 0, val start: String = "",
        val about: String = "", val outcome: LogTasks.Outcome = LogTasks.Outcome.DONE)

    /** 日志只写了月日时分秒：按今年算，算出来在将来就是去年的。 */
    fun time(stamp: String, now: Long): Long {
        val m = Regex("""(\d{2})-(\d{2}) (\d{2}):(\d{2}):(\d{2})""").find(stamp) ?: return 0L
        val (mo, d, h, mi, s) = m.destructured
        val c = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.MONTH, 0); set(Calendar.DAY_OF_MONTH, 1); set(Calendar.MILLISECOND, 0) }
        fun at(year: Int): Long { c.set(year, mo.toInt() - 1, d.toInt(), h.toInt(), mi.toInt(), s.toInt()); return c.timeInMillis }
        val y = c.get(Calendar.YEAR)
        return at(y).let { if (it > now + 86_400_000L) at(y - 1) else it }
    }

    /** live：正在跑的插件，还没有结果，先不列；行动页上面有。 */
    fun tasks(log: String, now: Long, live: Set<String> = emptySet()): List<Item> = LogTasks.split(log).filter { !it.isChat && it.title != "（任务开始前的记录）" && !(it.plugin in live && it.result.isEmpty()) }.map {
        Item(time(it.start, now), Kind.TASK, it.title.ifBlank { "未命名任务" }, (if (it.by.isEmpty()) "" else it.by + " · ") + LogTasks.userPreview(it.result).ifEmpty { "未记录结果" } + " · " + LogTasks.duration(it.seconds), start = it.start, about = LogTasks.kind(it), outcome = LogTasks.outcome(it)) }

    /** 同一组改动合成一行；整组都撤回了才算已撤回。 */
    fun files(entries: List<UndoLog.Entry>): List<Item> = entries.groupBy { it.group }.map { (_, g) ->
        val last = g.maxBy { it.time }; val live = g.lastOrNull { !it.undone }
        Item(last.time, Kind.FILE, UndoLog.verb(last) + " " + (if (g.size > 1) g.size.toString() + " 个文件" else last.shown.substringAfterLast('/')), last.shown, live == null, (live ?: last).id) }

    fun blocked(list: List<GateLog.Item>): List<Item> = list.map { Item(it.time, Kind.BLOCKED, it.what.ifBlank { it.tool }, it.why) }

    private fun day(t: Long) = Calendar.getInstance().apply { timeInMillis = t }.let { it.get(Calendar.YEAR) * 1000 + it.get(Calendar.DAY_OF_YEAR) }
    fun today(items: List<Item>, now: Long) = items.filter { day(it.time) == day(now) }

    /** 从新到旧，按天分组。 */
    fun days(items: List<Item>, now: Long): List<Pair<String, List<Item>>> = items.sortedByDescending { it.time }.groupBy { day(it.time) }.map { (k, v) ->
        (when (k) { day(now) -> "今天"; day(now - 86_400_000L) -> "昨天"; else -> SimpleDateFormat("M月d日", Locale.CHINA).format(Date(v[0].time)) }) to v }

    /** 今天每个小时有几条记录。 */
    fun hours(items: List<Item>, now: Long): List<Int> = today(items, now).groupingBy { Calendar.getInstance().apply { timeInMillis = it.time }.get(Calendar.HOUR_OF_DAY) }.eachCount().let { h -> List(24) { h[it] ?: 0 } }
}

/** 从同一份本地审计日志读取近期任务；列表只提供摘要，不把日志内容发送到模型。 */
@Composable
internal fun RecentTaskSection(activityLog: ActivityLog, running: Boolean, limit: Int = 5, onOpenAll: () -> Unit, onOpenTask: (String, String) -> Unit) {
    val now = remember(running) { System.currentTimeMillis() }
    val live = app.fds.plugin.livePlugins()
    val tasks by produceState<List<RecordFeed.Item>?>(null, activityLog, running, live) {
        value = withContext(Dispatchers.IO) { RecordFeed.tasks(activityLog.readAll(), now, live).asReversed().take(limit) }
    }
    val s = LocalSkin.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("最近任务", Modifier.weight(1f), style = Type.bodyStrong)
            Box(Modifier.offset(x = 12.dp)) { SkinText("任务记录", onClick = onOpenAll) }
        }
        SkinCard {
            val list = tasks
            if (list.isNullOrEmpty()) Text(if (list == null) "正在读取任务记录…" else "已完成的任务将显示在此处。", Modifier.padding(16.dp), style = Type.body, color = Color(s.muted))
            else list.forEachIndexed { i, t -> TaskRow(t, now, i == 0) { onOpenTask(t.start, t.title) } }
        }
    }
}

/** 行动页的「记录」：今天的概况、三个入口，再按时间列出任务、改动和拦截。 */
@Composable
fun RecordsPage(activityLog: ActivityLog, running: Boolean, onOpenLog: () -> Unit, onOpenTerminal: () -> Unit, onOpenJournal: () -> Unit,
                onOpenInbox: () -> Unit = {}, onOpenBin: () -> Unit = {}, onOpenTask: (String, String) -> Unit) {
    val c = LocalContext.current; val s = LocalSkin.current
    var tick by remember { mutableStateOf(0) }
    var tab by remember { mutableStateOf<RecordFeed.Kind?>(null) }
    var msg by remember { mutableStateOf("") }
    val now = remember(running, tick) { System.currentTimeMillis() }
    val live = app.fds.plugin.livePlugins()
    val all by produceState<List<RecordFeed.Item>?>(null, activityLog, running, tick, live) {
        value = withContext(Dispatchers.IO) {
            RecordFeed.tasks(activityLog.readAll(), now, live) + (try { RecordFeed.files(UndoLog.load(c)) } catch (e: Throwable) { emptyList() }) + RecordFeed.blocked(GateLog.list(c))
        }
    }
    val confirm = rememberConfirm()
    val today = RecordFeed.today(all.orEmpty(), now)
    fun n(k: RecordFeed.Kind) = if (all == null) "–" else today.count { it.kind == k }.toString()
    Split({ m -> DayRing(RecordFeed.hours(all.orEmpty(), now), if (all == null) "–" else today.size.toString(), m) },
        { m -> TileBox(m, "全部任务记录", 14.dp, Alignment.Start, onOpenLog) { Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(n(RecordFeed.Kind.TASK), style = Type.title); Text("任务", style = Type.small, color = Color(s.muted)) }
            GlyphIcon(Glyph.next, s.muted, 18) } } },
        { m -> NumTile("改动", n(RecordFeed.Kind.FILE), m, label = "仅看文件改动") { tab = RecordFeed.Kind.FILE } },
        { m -> NumTile("拦截", n(RecordFeed.Kind.BLOCKED), m, label = "仅看已拦截") { tab = RecordFeed.Kind.BLOCKED } })
    val inbox = remember { try { app.fds.tools.files.Inbox.count(c) } catch (e: Throwable) { 0 } }
    IconTiles(listOf(Triple(Glyph.term, "实时终端", onOpenTerminal), Triple(Glyph.calendar, "任务日记", onOpenJournal),
        Triple(Glyph.tray, if (inbox > 0) "收集箱 $inbox" else "收集箱", onOpenInbox), Triple(Glyph.bin, "回收站", onOpenBin)))
    SkinTabs(listOf(null to "全部", RecordFeed.Kind.FILE to "文件改动", RecordFeed.Kind.BLOCKED to "已拦截"), tab) { tab = it }
    if (msg.isNotEmpty()) Text(msg, style = Type.body, color = Color(s.primary))
    // 「文件改动」用完整的撤回面板：备份上限、撤回上个任务、逐条撤回都在里面
    if (tab == RecordFeed.Kind.FILE) { FdsCard { UndoPanel() }; return }
    val list = all?.filter { tab == null || it.kind == tab }
    if (list == null) Text("正在读取记录…", style = Type.body, color = Color(s.muted))
    else if (list.isEmpty()) Text(if (tab == null) "暂无记录。" else "暂无被拦截的操作。", style = Type.body, color = Color(s.muted))
    else for ((name, items) in RecordFeed.days(list.sortedByDescending { it.time }.take(30), now)) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(name, style = Type.bodyStrong)
        SkinCard { Column(Modifier.padding(vertical = 6.dp)) { items.forEachIndexed { i, x -> FeedRow(x, i == 0, i == items.lastIndex, { onOpenTask(x.start, x.title) }) {
            confirm.ask("撤回这组改动？", "将恢复旧内容或删除新建的文件。\n" + x.note) {
                msg = try { app.fds.tools.files.FsScope.asUser { UndoLog.undo(c, x.entry) } } catch (e: Exception) { "撤回失败：" + (e.message ?: "") }
                tick++
            }
        } } } }
    }
    if (tab == null) Row(Modifier.height(IntrinsicSize.Min)) { PlainTile("任务记录和项目", Modifier.weight(1f), onOpenLog) }
}

/** 最近任务的一行：图标是主要用到的工具，右边是结果和时间。 */
@Composable
private fun TaskRow(t: RecordFeed.Item, now: Long, first: Boolean, onOpen: () -> Unit) {
    val s = LocalSkin.current
    if (!first) SkinLine()
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onOpen).heightIn(min = 70.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(11.dp)).background(Color(s.tone.soft)), contentAlignment = Alignment.Center) { GlyphIcon(when (t.about) {
            "file" -> Glyph.folder; "web" -> Glyph.globe; "app" -> Glyph.phone; "time" -> Glyph.calendar; "code" -> Glyph.code; "image" -> Glyph.image; "plugin" -> Glyph.app; else -> Glyph.act }, s.primary, 22) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(t.title, style = Type.bodyStrong, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(t.note, style = Type.small, color = Color(s.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when (t.outcome) { LogTasks.Outcome.DONE -> Pill(t.outcome.word, s.flag.okBg, s.running); LogTasks.Outcome.FAILED -> Pill(t.outcome.word, s.flag.badBg, s.blocked); else -> Pill(t.outcome.word, s.bg, s.muted) }
            Text(ChatList.timeText(t.time, now), style = Type.small, color = Color(s.muted), maxLines = 1)
        }
    }
}

/** 时间线的一行：左边时间和方块，方块之间连线。 */
@Composable
private fun FeedRow(x: RecordFeed.Item, first: Boolean, last: Boolean, onOpen: () -> Unit, onUndo: () -> Unit) {
    val clock = 50.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
    val s = LocalSkin.current; val color = Color(if (x.kind == RecordFeed.Kind.BLOCKED) s.blocked else s.primary); val line = Color(s.tone.track)
    Row(Modifier.fillMaxWidth().then(if (x.kind == RecordFeed.Kind.TASK) Modifier.clickable(role = Role.Button, onClick = onOpen) else Modifier).heightIn(min = 66.dp).padding(horizontal = 16.dp)
        .drawBehind { val cx = (clock + 6.dp).toPx(); val mid = size.height / 2
            drawLine(line, Offset(cx, if (first) mid else 0f), Offset(cx, if (last) mid else size.height), 2.dp.toPx()) }, verticalAlignment = Alignment.CenterVertically) {
        Text(SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(x.time)), Modifier.width(clock), maxLines = 1, style = Type.small, fontFamily = FontFamily.Monospace, color = Color(s.muted))
        // 实心 = 改了东西或被拦下，空心 = 普通任务
        Box(Modifier.size(12.dp).background(if (x.kind == RecordFeed.Kind.TASK) Color(s.card) else color).then(if (x.kind == RecordFeed.Kind.TASK) Modifier.border(2.dp, color) else Modifier))
        Column(Modifier.weight(1f).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
            Text(x.title, style = Type.bodyStrong, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(x.note, style = Type.small, color = Color(s.muted), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        when {
            x.kind == RecordFeed.Kind.BLOCKED -> Pill("已拦截", s.flag.badBg, s.blocked, Modifier.padding(start = 8.dp))
            x.kind == RecordFeed.Kind.FILE && x.undone -> Text("已撤回", Modifier.padding(start = 8.dp), style = Type.small, color = Color(s.muted))
            x.kind == RecordFeed.Kind.FILE -> { Spacer(Modifier.width(8.dp)); SmallAction("撤回", onClick = onUndo) }
        }
    }
}
