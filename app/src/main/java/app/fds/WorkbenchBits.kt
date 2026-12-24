package app.fds

import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Build
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

/** 1.9.14 工作台：A 快捷开头 + B 一眼看全 + C 过程时间线。 */
object Workbench {
    val QUICK = listOf(
        "小程序" to "帮我做一个小程序：",
        "处理图片" to "帮我处理这张图片：",
        "整理文件" to "帮我整理输入筐里的文件：",
        "上网查" to "上网查一下："
    )
}

/** B：三个小数字。 */
@Composable
fun StatTiles(items: List<Pair<String, String>>, onTap: (Int) -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((k, it) in items.withIndex()) Column(
            Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.secondaryContainer)
                .clickable { onTap(k) }.padding(10.dp)
        ) {
            Text(it.first, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
            Text(it.second, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

/** C：她边做边汇报的话，竖线时间线，最后一条是正在做的。 */
@Composable
fun ThoughtTimeline(done: Boolean = false) {
    var said by remember { mutableStateOf(listOf<String>()) }
    LaunchedEffect(Unit) {
        while (true) {
            val th = try { TaskConsole.thoughts() } catch (e: Throwable) { emptyList() }
            if (th != said) said = th
            kotlinx.coroutines.delay(300)
        }
    }
    if (said.isEmpty()) return
    Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
        Box(Modifier.width(2.dp).fillMaxHeight().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((k, s) in said.takeLast(8).withIndex()) {
                val last = !done && k == said.takeLast(8).size - 1
                Text((if (last) "▸ " else "✓ ") + s.removePrefix("💬 ").take(200),
                    style = MaterialTheme.typography.bodyMedium, softWrap = true, modifier = Modifier.fillMaxWidth(),
                    color = if (last) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}


/** 1.9.155：行动页「今天的状态」：文件改动和外部连接。只读，不调 AI。 */
@Composable
fun TodayStatus(running: Boolean, onUndo: () -> Unit = {}, onRelay: () -> Unit = {}) {
    val c = androidx.compose.ui.platform.LocalContext.current
    val undo = remember(running) { try { UndoLog.load(c).count { !it.undone } } catch (e: Throwable) { -1 } }
    val relay = app.fds.relay.relaySummaryState(c)
    val tiles = listOf(
        Triple("文件改动", if (undo < 0) "查看记录" else "$undo 处可撤回", onUndo),
        Triple("外部连接", relay, onRelay)
    )
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("设备与安全", style = Type.bodyStrong)
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for ((k, v, action) in tiles) TileBox(Modifier.weight(1f).fillMaxHeight().heightIn(min = 72.dp), pad = 14.dp, align = androidx.compose.ui.Alignment.Start, onClick = action) {
                Text(k, Modifier.padding(top = 10.dp), style = Type.small, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(v, Modifier.padding(top = 3.dp, bottom = 10.dp), style = Type.bodyStrong, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        }
    }
}
