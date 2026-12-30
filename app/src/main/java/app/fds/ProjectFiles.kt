package app.fds

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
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
import java.io.File

/** 项目素材文件夹的小工具（纯逻辑的放在前面，方便测试）。 */
object ProjectFileOps {
    const val MAX_IMPORT = 50L * 1024 * 1024

    /** 文件名只留安全的字符。 */
    fun safeName(raw: String): String =
        raw.substringAfterLast('/').replace(Regex("[^\\w.\\-\\u4e00-\\u9fa5 ()（）]"), "_").trim().trim('.').take(80).ifEmpty { "文件" }

    /** 重名就加 (2)、(3)…… */
    fun uniqueName(name: String, exists: (String) -> Boolean): String {
        if (!exists(name)) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 2
        while (exists("$base ($i)$ext")) i++
        return "$base ($i)$ext"
    }

    fun sizeText(n: Long): String = when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f KB", n / 1024.0)
        else -> String.format(java.util.Locale.US, "%.1f MB", n / 1024.0 / 1024.0)
    }

    private val TEXT_EXT = setOf("txt", "md", "csv", "json", "xml", "html", "htm", "ini", "cfg", "yaml", "yml", "log", "kt", "java", "py", "js", "ts", "lua", "rwmod", "toml", "srt")

    /** 把项目里的一个文件读成文字：文本直接读，Word/Excel/PPT 抽出文字，其它（图片、PDF……）返回 null。 */
    fun textOf(f: File): String? {
        val ext = f.extension.lowercase()
        if (ext in TEXT_EXT) return app.fds.tools.files.DocText.decode(f.readBytes()).let { if (ext == "html" || ext == "htm") htmlText(it) else it }
        if (ext == "zip") return zipText(f)
        if (ext == "epub") return epubText(f)
        if (ext !in setOf("docx", "xlsx", "pptx")) return null
        return try {
            java.util.zip.ZipFile(f).use { z ->
                fun entry(n: String) = z.getEntry(n)?.let { e -> z.getInputStream(e).bufferedReader().readText() }
                when (ext) {
                    "docx" -> app.fds.tools.files.DocText.docxText(entry("word/document.xml") ?: "")
                    "xlsx" -> {
                        val shared = app.fds.tools.files.DocText.sharedStrings(entry("xl/sharedStrings.xml") ?: "")
                        app.fds.tools.files.DocText.sheets(z.entries().toList().map { it.name }, ::entry)
                            .joinToString("\n\n") { (name, n) -> "【" + name + "】\n" + app.fds.tools.files.DocText.sheetText(entry(n) ?: "", shared) }
                    }
                    else -> app.fds.tools.files.DocText.slides(z.entries().toList().map { it.name }, ::entry)
                        .mapIndexed { i, n -> "【第 " + (i + 1) + " 页】\n" + app.fds.tools.files.DocText.pptxSlideText(entry(n) ?: "") }.joinToString("\n\n")
                }
            }
        } catch (e: Exception) { null }
    }

    /** 纯逻辑：网页/电子书里的 HTML 变成文字。 */
    fun htmlText(s: String): String =
        app.fds.tools.files.DocText.unescape(
            s.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), "")
                .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</h[1-6]>|</li>"), "\n")
                .replace(Regex("<[^>]+>"), "")
        ).replace("&nbsp;", " ").replace(Regex("[ \\t]+"), " ").replace(Regex("\n\\s*\n\\s*\n+"), "\n\n").trim()

    /** 压缩包：先列出里面有什么，再把能读的文字文件（最多 10 个）的内容带上。 */
    fun zipText(f: File): String = java.util.zip.ZipFile(f).use { z ->
        val entries = z.entries().toList().filter { !it.isDirectory }
        val sb = StringBuilder("压缩包里有 " + entries.size + " 个文件：\n")
        for (e in entries.take(200)) sb.append("  ").append(e.name).append("（").append(sizeText(e.size.coerceAtLeast(0))).append("）\n")
        if (entries.size > 200) sb.append("  …还有 " + (entries.size - 200) + " 个\n")
        var shown = 0
        for (e in entries) {
            if (shown >= 10) break
            val ext = e.name.substringAfterLast('.', "").lowercase()
            if (ext !in TEXT_EXT || e.size > 2_000_000) continue
            val t = app.fds.tools.files.DocText.decode(z.getInputStream(e).use { it.readBytes() })
            sb.append("\n【").append(e.name).append("】\n").append(if (ext == "html" || ext == "htm") htmlText(t).take(3000) else t.take(3000)).append('\n')
            shown++
        }
        sb.toString()
    }

    /** 电子书 epub：把里面的网页按顺序连起来。 */
    fun epubText(f: File): String = java.util.zip.ZipFile(f).use { z ->
        z.entries().toList().filter { !it.isDirectory && Regex("(?i)\\.(x?html?)$").containsMatchIn(it.name) }.sortedBy { it.name }
            .joinToString("\n\n") { htmlText(z.getInputStream(it).bufferedReader().readText()) }.trim()
    }

    /** PDF：一页一页渲染成图片，在手机上识别文字（扫描件也行）。返回（文字, 总页数）。 */
    fun pdfText(f: File, fromPage: Int, pages: Int = 4): Pair<String, Int> {
        val pfd = android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
        android.graphics.pdf.PdfRenderer(pfd).use { r ->
            val total = r.pageCount
            val sb = StringBuilder()
            for (i in fromPage.coerceAtLeast(0) until minOf(total, fromPage.coerceAtLeast(0) + pages)) {
                r.openPage(i).use { page ->
                    val w = 1240
                    val h = (w.toFloat() * page.height / page.width.coerceAtLeast(1)).toInt().coerceIn(200, 3600)
                    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                    android.graphics.Canvas(bmp).drawColor(android.graphics.Color.WHITE)
                    page.render(bmp, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    val text = app.fds.tools.screen.ScreenOcr.recognize(bmp)?.text.orEmpty()
                    bmp.recycle()
                    sb.append("【第 ").append(i + 1).append(" 页】\n").append(text.ifBlank { app.fds.tools.files.SpecCards.NO_TEXT }).append("\n\n")
                }
            }
            return sb.toString().trim() to total
        }
    }

    /** 图片：在手机上识别里面的文字。 */
    fun imageText(f: File): String? {
        val opt = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(f.path, opt)
        var sample = 1
        while (opt.outWidth / sample > 2400 || opt.outHeight / sample > 2400) sample *= 2
        val bmp = Upright.decode(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val text = app.fds.tools.screen.ScreenOcr.recognize(bmp)?.text
        bmp.recycle()
        return text
    }

    /** 在后台复制（几十 MB 的文件会让界面卡住），好了回到界面线程说结果。 */
    fun importInBackground(c: Context, dir: File, uris: List<Uri>, done: (List<String>, Int) -> Unit) {
        val app = c.applicationContext; val ui = android.os.Handler(android.os.Looper.getMainLooper())
        Thread { val (ok, skipped) = importUris(app, dir, uris); ui.post { done(ok, skipped) } }.start()
    }

    /** 把用户选的文件复制进项目素材文件夹。返回（导进来的文件名, 没导进来的个数）。 */
    fun importUris(c: Context, dir: File, uris: List<Uri>): Pair<List<String>, Int> {
        val ok = mutableListOf<String>()
        var skipped = 0
        for (u in uris) {
            var target: File? = null
            try {
                val (name, size) = nameAndSize(c, u)
                if (size > MAX_IMPORT) { skipped++; continue }
                val to = File(dir, uniqueName(safeName(name)) { File(dir, it).exists() }); target = to
                // 有的应用不报大小，边复制边数
                c.contentResolver.openInputStream(u)!!.use { inp -> to.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var sum = 0L
                    while (true) { val n = inp.read(buf); if (n < 0) break; sum += n; check(sum <= MAX_IMPORT); out.write(buf, 0, n) }
                } }
                ok.add(to.name)
            } catch (e: Exception) { target?.delete(); skipped++ }   // 复制到一半的不留下
        }
        return ok to skipped
    }

    fun nameAndSize(c: Context, u: Uri): Pair<String, Long> {
        var name = "文件"
        var size = -1L
        try {
            c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cur ->
                if (cur.moveToFirst()) { name = cur.getString(0) ?: name; if (!cur.isNull(1)) size = cur.getLong(1) }
            }
        } catch (e: Exception) { }
        return name to size
    }

    val IMAGE_EXT = setOf("png", "jpg", "jpeg", "webp", "bmp", "gif", "heic", "heif")

    fun mime(f: File): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
}

/** 项目页里的「素材文件夹」：导入手机里的文件、打开、分享、删掉。AI 用 project 工具的 read_file 就能读。 */
@Composable
fun ProjectFilesCard(p: Projects.Project) {
    val c = LocalContext.current
    val dir = remember(p.id) { Projects.filesDir(c, p) }
    var tick by remember { mutableStateOf(0) }
    val files = remember(tick, p.id) { dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList() }
    var msg by remember { mutableStateOf("") }
    var askDel by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        msg = "正在导入 " + uris.size + " 个文件…"
        ProjectFileOps.importInBackground(c, dir, uris) { names, skipped ->
            msg = "已导入 " + names.size + " 个文件" + (if (skipped > 0) "，$skipped 个导入失败（过大或无法读取，单个文件上限 50 MB）" else "") + "。AI 执行任务时可读取。"
            tick++
        }
    }
    FdsCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("素材文件夹（" + files.size + "）", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { picker.launch(arrayOf("*/*")) }) { Text("＋ 导入文件") }
        }
        if (files.isEmpty()) Text("添加资料、设定文档、表格、图片，供 AI 后续读取（支持文本、Word、Excel、PPT、PDF、图片文字、zip、电子书）。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        for (f in files.take(50)) {
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().clickable { openFile(c, f) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(f.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                        Text(ProjectFileOps.sizeText(f.length()) + " · " + TimeSense.ago(f.lastModified()), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick = { shareFile(c, f) }) { Text("分享") }
                    if (askDel == f.name) TextButton(onClick = { f.delete(); askDel = ""; tick++ }) { Text("确认删", color = MaterialTheme.colorScheme.error) }
                    else TextButton(onClick = { askDel = f.name }) { Text("删除") }
                }
            }
        }
        if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
    }
}

private fun uriOf(c: Context, f: File): Uri = androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".fileprovider", f)

private fun openFile(c: Context, f: File) {
    try {
        c.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uriOf(c, f), ProjectFileOps.mime(f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "打开 " + f.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        android.widget.Toast.makeText(c, "未找到可打开此类文件的应用", android.widget.Toast.LENGTH_SHORT).show()
    }
}

private fun shareFile(c: Context, f: File) {
    try {
        c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType(ProjectFileOps.mime(f))
            .putExtra(Intent.EXTRA_STREAM, uriOf(c, f)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "分享 " + f.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) { }
}
