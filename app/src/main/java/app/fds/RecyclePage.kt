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
 * 回收站里有两种东西：手机里的（名字里带着原位置），和 FDS 自己文件夹里的（我的文件、工作区、收集箱）。
 * 自己文件夹里的，原位置写成 @ 开头、相对 FDS 数据目录的路径。更早删的只记了文件名，恢复到「我的文件」。
 */
internal object Recycle {
    /** inside：在 FDS 数据目录里的原位置；手机里的和没记下来的为空。 */
    class Item(val file: File, val name: String, val time: Long, val own: Boolean, val inside: String? = null) {
        val title get() = name.substringAfterLast('/')
        val from get() = if (inside != null) place(inside).substringBeforeLast('/', "") else if (own) "我的文件" else name.substringBeforeLast('/', "").ifEmpty { "手机存储" }
    }

    private const val OWN = "own"; private const val IN = "@"
    fun mark(rel: String) = IN + rel.replace('/', '｜')
    /** 回收站里的名字说它原来在 FDS 数据目录的哪里。1.9.349 以前从收集箱移除的，记的是整条系统路径。 */
    fun inside(name: String): String? { val s = RecycleNames.original(name)
        return if (s.startsWith(IN)) s.drop(1).ifEmpty { null } else if (Regex("data/(user/\\d+|data)/[^/]+/files/.+").matches(s)) s.substringAfter("/files/") else null }
    /** 给人看的位置。 */
    private fun place(rel: String) = when { rel.startsWith("userfiles/") -> "我的文件/" + rel.removePrefix("userfiles/"); rel.startsWith("code_ws/files/inbox/") -> "收集箱/" + rel.removePrefix("code_ws/files/inbox/")
        rel.startsWith("code_ws/") -> "工作区/" + rel.removePrefix("code_ws/"); else -> rel }

    fun list(dir: File): List<Item> {
        fun item(f: File, time: Long?, own: Boolean): Item { val i = inside(f.name); return Item(f, i ?: RecycleNames.original(f.name), time ?: f.lastModified(), own || i != null, i) }
        val phone = dir.listFiles().orEmpty().filter { it.name != OWN && "__" in it.name }.map { item(it, it.name.substringBefore("__").toLongOrNull(), false) }
        val own = File(dir, OWN).listFiles().orEmpty().map { item(it, it.name.substringBefore('_').toLongOrNull(), true) }
        return (phone + own).sortedByDescending { it.time }
    }

    /** 放回去。原位置已经有同名的不覆盖；先完整复制好，再从回收站拿掉。ownRoot 是「我的文件」。 */
    fun restore(item: Item, phoneRoot: File, ownRoot: File): String = synchronized(app.fds.update.JournalScan) {
        check(item.file.exists()) { "回收站中已无该文件" }
        val data = ownRoot.absoluteFile.parentFile!!
        val base = (if (item.inside != null) File(data, item.inside.substringBefore('/')).also { check(it.name == "userfiles" || it.name == "code_ws") { "原位置无效，未恢复" } } else if (item.own) ownRoot else phoneRoot).canonicalFile
        val name = if (item.inside != null) item.inside.substringAfter('/', "") else item.name
        var target = File(base, name).canonicalFile
        check(name.isNotEmpty() && target.path.startsWith(base.path + File.separator)) { "原位置无效，未恢复" }
        if (item.own) target = app.fds.plugin.Zips.free(target.parentFile!!, target.name)
        check(!target.exists()) { "原位置已有同名文件，未覆盖" }
        target.parentFile?.mkdirs()
        val ok = try { item.file.copyRecursively(target, overwrite = false) } catch (e: Exception) { target.deleteRecursively(); throw IllegalStateException("写入失败：" + (e.message ?: "存储空间可能不足")) }
        check(ok) { "恢复不完整，回收站中的文件已保留" }
        item.file.deleteRecursively()
        "已恢复到：" + if (item.inside != null) place(item.inside).substringBeforeLast('/') + "/" + target.name else if (item.own) "我的文件/" + target.name else item.name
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
            confirm.ask("清空回收站？", "其中 ${list.size} 项将永久删除，无法恢复。") { msg = "已清空，释放 " + StorageUsage.human(StorageUsage.clearRecycle(c)); tick++ }
        }
    })) {
        Text(if (list.isEmpty()) "回收站为空。已删除的文件将暂存于此，可随时恢复。" else "已删除的文件暂存于此，超过上限时自动清除最早的文件。", Modifier.padding(top = 4.dp, bottom = 14.dp), style = Type.body)
        if (msg.isNotEmpty()) Text(msg, Modifier.padding(bottom = 14.dp), style = Type.bodyStrong)
        if (list.isNotEmpty()) SkinCard { list.take(200).forEachIndexed { n, x ->
            if (n > 0) SkinLine()
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(x.title, style = Type.bodyStrong, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Text(x.from + " · " + day.format(java.util.Date(x.time)), style = Type.small, color = Color(s.muted), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                SkinText("恢复") {
                    msg = if (!x.own && !FsGuard.hasAllFilesPermission()) "需先授予 FDS「所有文件访问」权限，才能恢复至手机存储。" else
                        try { Recycle.restore(x, FsGuard.root(), File(c.filesDir, "userfiles")) } catch (e: Exception) { e.message ?: "未恢复" }
                    tick++
                }
            }
        } }
        if (list.size > 200) Text("仅显示最近 200 项。", Modifier.padding(top = 10.dp), style = Type.small, color = Color(s.muted))
    }
}
