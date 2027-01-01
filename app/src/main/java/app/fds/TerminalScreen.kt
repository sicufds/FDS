package app.fds

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** 哪里都能打开 AI 终端：把它设成 true，主界面就切到终端。 */
val terminalOpen = mutableStateOf(false)

/** 终端的样子：深浅两种外观下都是深色底。 */
internal object TermLook {
    val ask = Color(0xFFBBA6EE); val ink = Color(0xFFECE8F4); val muted = Color(0xFFA79FB8); val live = Color(0xFF7CC49A); val line = Color(0xFF443960)
    private val call = Color(0xFF9CC7F2); private val err = Color(0xFFEE938B); private val wait = Color(0xFFE2B056)
    val type = Type.small.copy(fontFamily = FontFamily.Monospace)
    @Composable fun bg() = Color(if (LocalSkin.current.card == -1) 0xFF1C1729 else 0xFF0A0712)
    fun edge(s: Skin) = if (s.card == -1) Color(0xFF1C1729) else Color(s.line)
    fun color(kind: String) = when (kind) { "task", "ask" -> ask; "ai", "user" -> ink; "call" -> call; "err" -> err; "wait" -> wait; "done" -> live; else -> muted }
    fun tag(kind: String) = when (kind) { "task" -> "══"; "ask" -> "→AI"; "ai" -> "AI>"; "user" -> "您>"; "call" -> "$"; "ok" -> "<"; "err" -> "!"; "wait" -> "?"; "done" -> "✓"; else -> "·" }
}

/** 筛选：全部 / 只看工具调用 / 只看 AI 说的话 / 只看出错。 */
fun terminalFilter(lines: List<AiTerminal.Line>, mode: String): List<AiTerminal.Line> = when (mode) {
    "tools" -> lines.filter { it.kind in setOf("call", "ok", "err", "wait", "task") }
    "ai" -> lines.filter { it.kind in setOf("ask", "ai", "user", "task", "done") }
    "err" -> lines.filter { it.kind == "err" || it.kind == "task" }
    else -> lines
}

/** 终端里显示的一条：用了什么工具，连同怎么用的和结果。单独的一行（AI 说的话、出错等）没有后两项。 */
internal class TermStep(val head: AiTerminal.Line, val detail: String? = null, val result: AiTerminal.Line? = null) {
    val outcome: String? get() = result?.text?.removePrefix(head.text + TerminalText.RESULT)
}

/** 把同一步的三行合成一条。同时有几个 AI 在操作时，按名字和工具各归各的；对不上的行原样保留，不丢。 */
internal fun terminalSteps(lines: List<AiTerminal.Line>): List<TermStep> {
    val out = ArrayList<TermStep>(); val open = HashMap<String, Int>()
    for (l in lines) {
        val detail = l.kind == "call" && l.who.isNotEmpty() && l.text.startsWith(TerminalText.DETAIL)
        val at = if (detail) out.indices.lastOrNull { val s = out[it]; s.head.who == l.who && s.head.kind == "call" && s.detail == null && s.result == null && it in open.values }
            else if (l.who.isNotEmpty() && (l.kind == "ok" || l.kind == "err") && TerminalText.RESULT in l.text) open.remove(l.who + "|" + l.text.substringBefore(TerminalText.RESULT)) else null
        if (at != null) { val s = out[at]; out[at] = if (detail) TermStep(s.head, l.text.removePrefix(TerminalText.DETAIL)) else TermStep(s.head, s.detail, l); continue }
        if (l.kind == "call" && l.who.isNotEmpty()) open[l.who + "|" + l.text] = out.size
        out.add(TermStep(l))
    }
    return out
}

/** 每分钟只标一次时间：这一行前面要不要写时间。 */
internal fun terminalMinute(lines: List<AiTerminal.Line>, i: Int): String? =
    AiTerminal.clock(lines[i].time).take(5).takeIf { i == 0 || AiTerminal.clock(lines[i - 1].time).take(5) != it }

@Composable
internal fun TermLine(l: AiTerminal.Line, maxLines: Int = Int.MAX_VALUE, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(TermLook.tag(l.kind), Modifier.width(28.dp), style = TermLook.type, color = TermLook.color(l.kind), maxLines = 1, softWrap = false)
        Text((if (l.who.isNotEmpty()) "[" + l.who + "] " else "") + l.text, Modifier.weight(1f), style = TermLook.type, color = TermLook.color(l.kind), maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

/** 合成一条的操作：第一行是谁、用了什么、花了多久，下面是怎么用的；没成功的写明原因。short：只占一行，写最有用的那句。 */
@Composable
internal fun TermStepLine(s: TermStep, short: Boolean = false, modifier: Modifier = Modifier) {
    if (s.detail == null && s.result == null) return TermLine(s.head, if (short) 1 else Int.MAX_VALUE, modifier)
    val bad = s.result?.kind == "err"; val c = TermLook.color(if (bad) "err" else "call")
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(TermLook.tag(if (bad) "err" else "call"), Modifier.width(28.dp), style = TermLook.type, color = c, maxLines = 1, softWrap = false)
        if (short) Text(if (bad) s.outcome.orEmpty() else s.detail ?: s.head.text, Modifier.weight(1f), style = TermLook.type, color = c, maxLines = 1, overflow = TextOverflow.Ellipsis)
        else Column(Modifier.weight(1f)) {
            Text(androidx.compose.ui.text.buildAnnotatedString {
                append("[" + s.head.who + "] " + s.head.text)
                if (!bad) s.outcome?.let { pushStyle(androidx.compose.ui.text.SpanStyle(color = TermLook.live)); append("  " + it.replace("（", " ").replace("）", "")); pop() }
            }, style = TermLook.type, color = c)
            s.detail?.let { Text(it, style = TermLook.type, color = TermLook.muted) }
            if (bad) Text(s.outcome.orEmpty(), style = TermLook.type, color = c)
        }
    }
}

@Composable
internal fun TermCursor(live: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("$", style = TermLook.type, color = TermLook.live)
        Box(Modifier.size(8.dp, 14.dp).graphicsLayer { alpha = if (live) 1f else 0.4f }.background(TermLook.live))
    }
}

/**
 * AI 终端：把 AI 的调动过程原样摊开给你看。只能看、能长按选中复制，没有输入框，改不了任何东西。
 * 新行出来会自动滚到底；你往上翻的时候不打扰你，点“回到最新”再跟上。
 */
@Composable
fun TerminalScreen(running: () -> Boolean, embedded: Boolean = false, onBack: () -> Unit) {
    val context = LocalContext.current; val s = LocalSkin.current
    var ver by remember { mutableStateOf(-1) }
    var lines by remember { mutableStateOf(AiTerminal.all()) }
    var mode by remember { mutableStateOf("all") }
    var live by remember { mutableStateOf(running()) }
    // 外部 AI 操作时手机里没有任务在跑，也要写清楚是谁在用
    var remote by remember { mutableStateOf(AiTerminal.remoteName()) }
    // 打开终端之后才出现的行会淡入；打开时已有的行直接显示
    val openedAt = remember { System.currentTimeMillis() }
    LaunchedEffect(Unit) {
        while (true) {
            if (AiTerminal.version != ver) { ver = AiTerminal.version; lines = AiTerminal.all() }
            live = running(); remote = AiTerminal.remoteName()
            kotlinx.coroutines.delay(if (live || remote != null) 400 else 1500)
        }
    }
    val shown = remember(lines, mode) { terminalSteps(terminalFilter(lines, mode)) }; val heads = remember(shown) { shown.map { it.head } }
    val list = rememberLazyListState()
    val atBottom = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= shown.size - 1 } ?: true
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(list.isScrollInProgress) { if (list.isScrollInProgress) follow = atBottom }
    LaunchedEffect(shown.size, mode, follow) { if (follow && shown.isNotEmpty()) list.scrollToItem(shown.size) }
    Column((if (embedded) Modifier.fillMaxSize() else Modifier.fillMaxSize().background(Color(s.bg)).systemBarsPadding()).padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SkinHead("实时终端", onBack) {
            Text(if (live) "运行中" else remote?.let { it.substringBefore(" #") + " 操作中" } ?: "暂无任务", Modifier.weight(1f, fill = false), style = Type.small.copy(fontWeight = FontWeight.SemiBold),
                color = Color(if (live || remote != null) s.running else s.muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
            IconTap(Glyph.copy, "复制全部") {
                copyText(context, AiTerminal.dump())
                android.widget.Toast.makeText(context, "已复制全部 " + lines.size + " 行", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        SkinTabs(listOf("all" to "全部", "tools" to "工具", "ai" to "AI", "err" to "出错"), mode) { mode = it; follow = true }
        val shape = Round.card
        Box(Modifier.weight(1f).fillMaxWidth().clip(shape).background(TermLook.bg()).border(1.dp, TermLook.edge(s), shape)) {
            if (shown.isEmpty()) Text(if (lines.isEmpty()) "暂无记录。AI 执行任务时，此处逐行显示提问、工具调用和结果。\n\n→AI 提问　AI> 回答　$ 使用工具　< 结果　! 错误　? 等待批准\n\n只读。此处仅显示本次启动以来的内容，关闭 FDS 后不再显示；任务日志另外保存在本机，保留最近 7 天，可在「日志」中查看、导出和清空。" else "没有符合筛选条件的记录。",
                Modifier.padding(14.dp), style = TermLook.type, color = TermLook.muted)
            else SelectionContainer {
                LazyColumn(state = list, contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(shown.size) { i ->
                        val l = heads[i]; val fresh = l.time >= openedAt
                        val a = remember(l) { Animatable(if (fresh) 0f else 1f) }
                        LaunchedEffect(l) { if (fresh) a.animateTo(1f, tween(320)) }
                        Column {
                            terminalMinute(heads, i)?.let {
                                Row(Modifier.padding(top = if (i > 0) 8.dp else 0.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(it, style = TermLook.type, color = TermLook.muted); Box(Modifier.weight(1f).height(1.dp).background(TermLook.line))
                                }
                            }
                            TermStepLine(shown[i], modifier = Modifier.graphicsLayer { alpha = a.value; translationX = (1f - a.value) * 6.dp.toPx() })
                        }
                    }
                    item { TermCursor(live || remote != null) }
                }
            }
            if (!follow && shown.isNotEmpty()) Text("返回最新", Modifier.align(Alignment.BottomEnd).padding(12.dp).clip(Round.button).background(Color(s.block)).clickable { follow = true }
                .heightIn(min = 44.dp).wrapContentHeight().padding(horizontal = 16.dp), style = Type.bodyStrong, color = Color.White)
        }
    }
}
