package app.fds

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.tools.files.FsGuard
import app.fds.tools.files.RecycleNames
import java.io.File

/**
 * 回收站里有两种东西：手机里被 AI 删掉或覆盖的（名字里带着原位置），
 * 和用户自己从「我的文件」删的（在 own 里，只有文件名，恢复到「我的文件」）。
 */
internal object Recycle {
    class Item(val file: File, val name: String, val time: Long, val own: Boolean) {
        val title get() = name.substringAfterLast('/')
        val from get() = if (own) "我的文件" else name.substringBeforeLast('/', "").ifEmpty { "手机存储" }
    }

    private const val OWN = "own"
    fun list(dir: File): List<Item> {
        val phone = dir.listFiles().orEmpty().filter { it.name != OWN && "__" in it.name }.map { Item(it, RecycleNames.original(it.name), it.name.substringBefore("__").toLongOrNull() ?: it.lastModified(), false) }
        val own = File(dir, OWN).listFiles().orEmpty().map { Item(it, it.name.substringAfter("__"), it.name.substringBefore('_').toLongOrNull() ?: it.lastModified(), true) }
        return (phone + own).sortedByDescending { it.time }
    }

    /** 放回去。原位置已经有同名的不覆盖；先完整复制好，再从回收站拿掉。 */
    fun restore(item: Item, phoneRoot: File, ownRoot: File): String = synchronized(app.fds.update.JournalScan) {
        check(item.file.exists()) { "回收站里已经没有它了" }
        val base = (if (item.own) ownRoot else phoneRoot).canonicalFile
        var target = File(base, item.name).canonicalFile
        check(target.path.startsWith(base.path + File.separator)) { "原位置不对，没有恢复" }
        if (item.own) { var n = 2; val dot = item.name.lastIndexOf('.').takeIf { it > 0 } ?: item.name.length
            while (target.exists()) target = File(base, item.name.take(dot) + " ($n)" + item.name.drop(dot)).also { n++ } }
        check(!target.exists()) { "原来的位置已经有同名文件，没有覆盖" }
        target.parentFile?.mkdirs()
        val ok = try { item.file.copyRecursively(target, overwrite = false) } catch (e: Exception) { target.deleteRecursively(); throw IllegalStateException("没有写进去：" + (e.message ?: "存储空间可能不够")) }
        check(ok) { "没有完整恢复，回收站里的还在" }
        item.file.deleteRecursively()
        "已恢复到：" + if (item.own) "我的文件/" + target.name else item.name
    }
}

@Composable
internal fun RecyclePage(onBack: () -> Unit) {
    val c = LocalContext.current; val s = LocalSkin.current; val confirm = rememberConfirm()
    var tick by remember { mutableStateOf(0) }; var msg by remember { mutableStateOf("") }
    val list = remember(tick) { Recycle.list(FsGuard.recycleDir(c)) }
    val day = remember { java.text.SimpleDateFormat("M月d日 HH:mm", java.util.Locale.CHINA) }
    SkinPage("回收站", onBack, bottom = if (list.isEmpty()) null else ({
        SkinButton("全部清空", Modifier.fillMaxWidth(), filled = false) {
            confirm.ask("清空回收站？", "里面的 ${list.size} 项会永久删除，不能再恢复。") { msg = "已清空，腾出 " + StorageUsage.human(StorageUsage.clearRecycle(c)); tick++ }
        }
    })) {
        Text(if (list.isEmpty()) "回收站是空的。删除的文件会先放在这里，需要时可以找回。" else "删除的文件先放在这里。超过上限时，最早的会被清掉。", Modifier.padding(top = 4.dp, bottom = 14.dp), style = Type.body)
        if (msg.isNotEmpty()) Text(msg, Modifier.padding(bottom = 14.dp), style = Type.bodyStrong)
        if (list.isNotEmpty()) SkinCard { list.take(200).forEachIndexed { n, x ->
            if (n > 0) SkinLine()
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(x.title, style = Type.bodyStrong, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Text(x.from + " · " + day.format(java.util.Date(x.time)), style = Type.small, color = Color(s.muted), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                SkinText("恢复") {
                    msg = if (!x.own && !FsGuard.hasAllFilesPermission()) "要先给 FDS「所有文件访问」权限，才能放回手机里。" else
                        try { Recycle.restore(x, FsGuard.root(), File(c.filesDir, "userfiles")) } catch (e: Exception) { e.message ?: "没有恢复" }
                    tick++
                }
            }
        } }
        if (list.size > 200) Text("只显示最近 200 项。", Modifier.padding(top = 10.dp), style = Type.small, color = Color(s.muted))
    }
}
