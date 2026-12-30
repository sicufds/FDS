package app.fds.net

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.rememberConfirm

/** 一件没下完的下载：进度、暂停、继续、删除。删除要再确认一次。 */
@Composable
internal fun DownloadRow(i: Downloads.Item) {
    val confirm = rememberConfirm(); val run = i.phase == Downloads.Phase.RUN
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(i.title, style = MaterialTheme.typography.bodyMedium)
        if (i.total > 0) LinearProgressIndicator(progress = { (i.done.toFloat() / i.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth()) else if (run) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(when (i.phase) { Downloads.Phase.RUN -> if (Downloads.waiting(i)) "排队中" else if (i.done == 0L && i.note.isEmpty()) "正在连接" else "后台下载中，可离开本页"; Downloads.Phase.PAUSED -> "已暂停"; Downloads.Phase.FAILED -> "下载未完成"; Downloads.Phase.DONE -> "已下载" } +
            (if (i.done > 0) " · ${i.sized}" + (if (i.total > 0) " · ${i.percent}%" else "") else "") + if (i.note.isEmpty()) "" else "\n" + i.note, style = MaterialTheme.typography.bodySmall)
        Row { if (run) TextButton(onClick = { Downloads.pause(i.id) }) { Text("暂停") } else if (i.phase != Downloads.Phase.DONE) TextButton(onClick = { Downloads.go(i.id) }) { Text("继续下载") }
            TextButton(onClick = { confirm.ask("删除这个下载？", "「${i.title}」已下载的 ${Transfer.human(i.done)} 将一并删除，再次使用需重新下载。如仅需中止，请选择「暂停」。") { Downloads.delete(i.id) } }) { Text("删除") } }
    }
}

/** 所有没下完的。没有就什么都不显示。 */
@Composable
internal fun DownloadList() { val c = LocalContext.current; LaunchedEffect(Unit) { Downloads.init(c) }
    val l = Downloads.items.filter { it.phase != Downloads.Phase.DONE }; if (l.isEmpty()) return
    Text("下载", style = MaterialTheme.typography.titleMedium); for (i in l) DownloadRow(i) }
