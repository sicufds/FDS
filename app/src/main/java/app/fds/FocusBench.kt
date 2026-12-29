package app.fds

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import kotlinx.coroutines.launch

/** 1.9.16 专注台：把一件东西摆上台，和 AI 一起认真改。台面在编程工作区 bench/ 下。 */
object FocusBench {
    // 1.9.17：放在 files/ 下（大文件区，1GB），不占代码区 20MB
    const val DIR = "files/bench"
    const val ORIG = ".orig"
    const val ROUND = ".round"

    class Op(val type: Int, val text: String) // 0 相同 1 删 2 加
    class Hunk(val index: Int, val ops: List<Op>)

    /** 逐行对比（最长公共子序列）；太大就整份当一处改动。 */
    fun diff(a: List<String>, b: List<String>): List<Op> {
        val n = a.size; val m = b.size
        if (n.toLong() * m > 2_500_000L) return a.map { Op(1, it) } + b.map { Op(2, it) }
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0)
            dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        val out = ArrayList<Op>()
        var i = 0; var j = 0
        while (i < n && j < m) {
            when {
                a[i] == b[j] -> { out.add(Op(0, a[i])); i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> { out.add(Op(1, a[i])); i++ }
                else -> { out.add(Op(2, b[j])); j++ }
            }
        }
        while (i < n) out.add(Op(1, a[i++]))
        while (j < m) out.add(Op(2, b[j++]))
        return out
    }

    fun hunks(ops: List<Op>): List<Hunk> {
        val res = ArrayList<Hunk>(); var cur = ArrayList<Op>()
        for (o in ops) {
            if (o.type == 0) { if (cur.isNotEmpty()) { res.add(Hunk(res.size, cur)); cur = ArrayList() } }
            else cur.add(o)
        }
        if (cur.isNotEmpty()) res.add(Hunk(res.size, cur))
        return res
    }

    /** 把「不要」的几处换回旧的，其余用新的。 */
    fun apply(ops: List<Op>, rejected: Set<Int>): List<String> {
        val out = ArrayList<String>(); var h = -1; var inHunk = false
        for (o in ops) {
            if (o.type == 0) { inHunk = false; out.add(o.text); continue }
            if (!inHunk) { h++; inHunk = true }
            val keepOld = h in rejected
            if ((o.type == 1 && keepOld) || (o.type == 2 && !keepOld)) out.add(o.text)
        }
        return out
    }

    fun root(c: Context): File = File(app.fds.tools.device.CodeWorkspace.root(c), DIR).also { it.mkdirs() }
    fun files(c: Context): List<File> = root(c).walkTopDown().onEnter { it.name != ORIG && it.name != ROUND }
        .filter { it.isFile }.sortedBy { it.path }.toList()
    fun rel(c: Context, f: File) = f.relativeTo(root(c)).path

    fun direction(c: Context) = prefs(c).getString("direction", "") ?: ""
    fun setDirection(c: Context, s: String) = prefs(c).edit().putString("direction", s.take(2000)).apply()
    private fun prefs(c: Context) = c.getSharedPreferences("focus_bench", Context.MODE_PRIVATE)

    fun put(c: Context, uri: Uri): String {
        var name = "file"
        c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) name = it.getString(0) ?: name }
        name = name.replace(Regex("[/\\\\]"), "_")
        val dst = File(root(c), name)
        c.contentResolver.openInputStream(uri)?.use { i -> dst.outputStream().use { i.copyTo(it) } }
        if (dst.extension.lowercase() in ZIP_EXT) {
            // 1.9.17：压缩包（模组包等）解开成同名文件夹再摆上台，改完点「打包存回手机」
            val folder = File(root(c), name.substringBeforeLast('.'))
            unzip(dst, folder)
            dst.delete()
            val o = File(File(root(c), ORIG), folder.name)
            if (!o.exists()) folder.copyRecursively(o, true)
            prefs(c).edit().putStringSet("packs", packs(c) + name).apply()
            return folder.name
        }
        val orig = File(File(root(c), ORIG), name); orig.parentFile?.mkdirs()
        if (!orig.exists()) dst.copyTo(orig, true)
        return name
    }

    /** 1.9.18：专注台里能用的工具（其余一律藏起来）。 */
    fun allowedTool(id: String) = id.startsWith("code.") || id.startsWith("file.") || id == "memory" || id in setOf("ws.zip", "ws.export", "file.inspect", "web.search", "web.fetch", "calc.eval", "user.ask", "vision.look", "memory.recall", "image.gen")

    // ---- 1.9.18 多个 AI 分工 ----
    class Role(val name: String, val duty: String, val on: Boolean, val provider: String = "")

    val DEFAULT_ROLES = listOf(
        Role("主力", "动手改：按用户的话和方向板改台上的东西", true),
        Role("检查员", "找错：只看这一轮改动，用 code.check / code.exec 验，发现真正的错误就小处修正；没错就别动", true),
        Role("参谋", "出主意：从体验、外观、风险等角度给 2-3 个改进方向，只说不改", false)
    )

    fun roles(c: Context): List<Role> {
        val s = prefs(c).getString("roles", null) ?: return DEFAULT_ROLES
        return s.lines().mapNotNull { l -> val p = l.split("\u0001"); if (p.size >= 3) Role(p[0], p[1], p[2] == "1", p.getOrElse(3) { "" }) else null }.ifEmpty { DEFAULT_ROLES }
    }
    fun saveRoles(c: Context, rs: List<Role>) = prefs(c).edit().putString("roles",
        rs.joinToString("\n") { listOf(it.name, it.duty, if (it.on) "1" else "0", it.provider).joinToString("\u0001") { s -> s.replace("\n", " ") } }).apply()

    /** 主力做完后接着上场的（参谋只在用户点「出主意」时上场）。 */
    fun followers(rs: List<Role>) = rs.filter { it.on && it.name != "主力" && it.name != "参谋" }

    fun rolePrompt(c: Context, r: Role, userMsg: String): String =
        prompt(c, "【你在这张台上的角色：${r.name}】你的分工：${r.duty}。" +
            (if (r.name == "主力") "" else "台上还有其他 AI；前一位刚按用户的要求改过，你只做自己的分工，别重做。") +
            (if (r.name == "参谋") "只说不改：不要调用任何会写文件的工具。" else "") +
            "用户原话：" + userMsg)

    fun roleOf(task: String): String = Regex("【你在这张台上的角色：([^】]+)】").find(task)?.groupValues?.get(1) ?: ""

    val ZIP_EXT = setOf("zip", "rwmod")
    fun packs(c: Context): Set<String> = prefs(c).getStringSet("packs", emptySet())?.toSet() ?: emptySet()

    private fun unzip(zip: File, dir: File) {
        dir.mkdirs()
        val rootPath = dir.canonicalPath + File.separator
        java.util.zip.ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val out = File(dir, e.name)
                if (!out.canonicalPath.startsWith(rootPath)) continue
                if (e.isDirectory) out.mkdirs() else { out.parentFile?.mkdirs(); out.outputStream().use { z.copyTo(it) } }
            }
        }
    }

    /** 把台上的文件夹重新打成压缩包，写到用户选的位置。 */
    fun pack(c: Context, pack: String, out: java.io.OutputStream) {
        val folder = File(root(c), pack.substringBeforeLast('.'))
        java.util.zip.ZipOutputStream(out.buffered()).use { z ->
            folder.walkTopDown().filter { it.isFile }.forEach { f ->
                z.putNextEntry(java.util.zip.ZipEntry(f.relativeTo(folder).path.replace('\\', '/')))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
    }

    /** 每轮动手前拍一张快照，做完和它比。 */
    fun snapshot(c: Context) {
        val r = File(root(c), ROUND); r.deleteRecursively(); r.mkdirs()
        // 1.9.27：只拍文字文件（对比也只比文字），不再每轮复制几十 MB 的图和音乐
        for (f in files(c)) { if (!isText(f)) continue; val t = File(r, rel(c, f)); t.parentFile?.mkdirs(); f.copyTo(t, true) }
    }

    fun isText(f: File) = f.length() < 1_500_000 && f.extension.lowercase() !in setOf("png", "jpg", "jpeg", "gif", "webp", "zip", "apk", "pdf", "mp3", "mp4", "so", "jar", "rwmod", "ogg", "wav", "ttf", "otf", "bin")

    /** 这一轮改了哪些文件：文件名 → 逐行对比。新增的文件旧内容当空。 */
    fun changes(c: Context): Map<String, List<Op>> {
        val r = File(root(c), ROUND); if (!r.isDirectory) return emptyMap()
        val res = LinkedHashMap<String, List<Op>>()
        for (f in files(c)) {
            if (!isText(f)) continue
            val old = File(r, rel(c, f))
            val a = if (old.isFile) old.readText() else ""
            val b = f.readText()
            if (a != b) res[rel(c, f)] = diff(if (a.isEmpty()) emptyList() else a.lines(), b.lines())
        }
        return res
    }

    fun settle(c: Context, name: String, ops: List<Op>, rejected: Set<Int>) {
        if (rejected.isNotEmpty()) File(root(c), name).writeText(apply(ops, rejected).joinToString("\n"))
    }
    fun endRound(c: Context) { File(root(c), ROUND).deleteRecursively() }

    fun restoreAll(c: Context) {
        val o = File(root(c), ORIG); if (!o.isDirectory) return
        o.walkTopDown().filter { it.isFile }.forEach { it.copyTo(File(root(c), it.relativeTo(o).path), true) }
        endRound(c)
    }

    fun clear(c: Context) { root(c).deleteRecursively(); root(c); prefs(c).edit().remove("packs").apply() }

    fun prompt(c: Context, msg: String): String {
        // 1.9.27：文件多时只给概况（以前把几百个文件名全塞进去，每次问 AI 都多发十几万字）
        val all = files(c)
        val list = if (all.isEmpty()) "（暂无文件，可以在 $DIR/ 下新建）"
            else if (all.size <= 30) all.joinToString("、") { "$DIR/" + rel(c, it) }
            else "共 " + all.size + " 个文件（" + all.groupingBy { it.extension.lowercase().ifEmpty { "无后缀" } }.eachCount().entries.sortedByDescending { it.value }.take(8).joinToString("、") { it.key + "×" + it.value } +
                "），顶层：" + all.map { rel(c, it).substringBefore('/') }.distinct().take(10).joinToString("、") { "$DIR/$it" } + "。要看具体有哪些文件用 code.ls 或 code.grep"
        val dir = direction(c).ifBlank { "（用户尚未写）" }
        val pk = packs(c)
        val packNote = if (pk.isEmpty()) "" else "注意：" + pk.joinToString("、") + " 是压缩包，已解开成 $DIR/ 下的同名文件夹，直接改里面的文件；整个模组不用你打包，用户会在台上点击「打包存回手机」。\n"
        return packNote + "【专注台】你和用户在专注台上一起认真打磨一件东西。台上的东西在编程工作区 $DIR/ 里：$list。" +
            "只能用 code.* 工具读改 $DIR/ 下的文件（别碰 $DIR/$ORIG 和 $DIR/$ROUND，那是备份）；不要打开其他应用、不要动手机上其他东西。用户要把某个文件存到手机（如「发给我」「导出」「存到下载」）时，直接用 ws.export 一步存到 Download，不要先复制、不要写脚本。\n" +
            "【方向板】（动手前先对照，不要跑偏；和用户这次的话冲突时先问用户）：\n$dir\n" +
            "贴图：用 code.exec 跑 Python，import fds_tex 来拼装；新图存成新文件不覆盖原图，并用 fds_tex.preview 把对比图存到 $DIR/preview.png 给用户看。你自己看不到图（除非用 vision.look），不要说你看过效果；要问用户觉得怎么样，用 user.ask 并把 image 设为 $DIR/preview.png。" +
            "做法：先读懂要改的地方；小处用 code.edit 精确改，不要整份重写；改完能用 code.check 查的先查；用户只是在讨论方向、没让你动手时，只给几个方案让他挑，不要改。" +
            "最后用三五句大白话说改了什么、为什么（用户会在台上逐条看改动、决定留不留）。\n【用户这次说】" + msg
    }
}

/** 1.9.21：点一下图全屏看，两指缩放、拖动，双击还原，点「关闭」退出。像素放大不模糊。 */
@Composable
fun ZoomImage(bmp: android.graphics.Bitmap, desc: String, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    androidx.compose.foundation.Image(bmp.asImageBitmap(), desc, modifier.clickable { open = true },
        filterQuality = androidx.compose.ui.graphics.FilterQuality.None)
    if (open) FullWindow({ open = false }, true) {
        var scale by remember { mutableStateOf(1f) }
        var off by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(Color(0xFF111318))
            .androidx_pointer { s, p -> scale = (scale * s).coerceIn(1f, 12f); off = if (scale <= 1f) androidx.compose.ui.geometry.Offset.Zero else off + p }
            .androidx_doubleTap { scale = if (scale > 1.5f) 1f else 3f; off = androidx.compose.ui.geometry.Offset.Zero }) {
            androidx.compose.foundation.Image(bmp.asImageBitmap(), desc,
                Modifier.fillMaxSize().androidx_graphics(scale, off),
                filterQuality = androidx.compose.ui.graphics.FilterQuality.None)
            Row(Modifier.fillMaxWidth().safeDrawingPadding().padding(12.dp)) {
                Text("双指缩放 · 双击切换", color = Color(0xFFCCCCCC), style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f).padding(top = 12.dp))
                Button(onClick = { open = false }) { Text("关闭") }
            }
        }
    }
}

private fun Modifier.androidx_graphics(s: Float, o: androidx.compose.ui.geometry.Offset) =
    this.then(Modifier.graphicsLayer { scaleX = s; scaleY = s; translationX = o.x; translationY = o.y })
private fun Modifier.androidx_pointer(onT: (Float, androidx.compose.ui.geometry.Offset) -> Unit) =
    this.then(Modifier.pointerInput(Unit) { detectTransformGestures { _, pan, zoom, _ -> onT(zoom, pan) } })
private fun Modifier.androidx_doubleTap(onD: () -> Unit) =
    this.then(Modifier.pointerInput(Unit) { detectTapGestures(onDoubleTap = { onD() }) })

/** 工作台任务卡里也显示专注台的对比图。 */
@Composable
fun BenchPreview(key: Any?) {
    val c = LocalContext.current
    val f = File(FocusBench.root(c), "preview.png")
    var stamp by remember { mutableStateOf(0L) }
    LaunchedEffect(key) { while (true) { if (f.lastModified() != stamp) stamp = f.lastModified(); kotlinx.coroutines.delay(1500) } }
    val bmp = remember(stamp) { if (f.isFile) try { android.graphics.BitmapFactory.decodeFile(f.path) } catch (e: Throwable) { null } else null }
    if (bmp != null) {
        ZoomImage(bmp, "对比图", Modifier.fillMaxWidth().clip(Round.small))
        Text("点击图片全屏查看", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun FocusBenchPage(running: Boolean, lastTask: String, answer0: String, onRun: (String, String) -> Unit, onStop: () -> Unit, onBack: () -> Unit) {
    val c = LocalContext.current
    // 1.9.17：只显示专注台自己的那一轮，不显示工作台其它任务的回答
    val mine = lastTask.contains("【专注台】")
    val answer = if (mine) answer0 else ""
    var tick by remember { mutableStateOf(0) }
    val files = remember(tick, running) { try { FocusBench.files(c) } catch (e: Throwable) { emptyList() } }
    var dir by remember { mutableStateOf(FocusBench.direction(c)) }
    var sel by remember { mutableStateOf("") }
    var packing by remember { mutableStateOf("") }
    var roles by remember { mutableStateOf(FocusBench.roles(c)) }
    var queue by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(listOf<String>()) }
    var userMsg by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var addingRole by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf("") }
    val saveTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { u ->
        if (u != null && packing.isNotEmpty()) try {
            c.contentResolver.openOutputStream(u)?.use { FocusBench.pack(c, packing, it) }
            err = "已存好：$packing"
        } catch (e: Throwable) { err = "保存失败：" + (e.message ?: "") }
        packing = ""
    }
    var saving by remember { mutableStateOf("") }
    val saveOne = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { u ->
        if (u != null && saving.isNotEmpty()) try {
            c.contentResolver.openOutputStream(u)?.use { o -> File(saving).inputStream().use { it.copyTo(o) } }
            err = "已存好：" + File(saving).name
        } catch (e: Throwable) { err = "保存失败：" + (e.message ?: "") }
        saving = ""
    }
    var msg by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var sure by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        for (u in uris) try { sel = FocusBench.put(c, u) } catch (e: Throwable) { err = "添加失败：" + (e.message ?: "") }
        tick++
    }
    // 1.9.27：对比改动放到后台算，不卡界面
    var changes by remember { mutableStateOf<Map<String, List<FocusBench.Op>>>(emptyMap()) }
    LaunchedEffect(tick, running) {
        changes = if (running) emptyMap() else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { try { FocusBench.changes(c) } catch (e: Throwable) { emptyMap() } }
    }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val rejected = remember(changes) { mutableStateMapOf<String, Set<Int>>() }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("‹ 返回") }
            Text("专注台", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            Text("自动备份原件", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {

        // 方向板
        // 1.9.41：三块都能收起，点标题展开/收起；东西多了不用一直往下滑
        var openDir by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
        var openDesk by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(true) }
        var openChg by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
        val expandedHunks = remember(changes) { mutableStateMapOf<String, Boolean>() }
        FdsCard {
            Text((if (openDir) "▾ " else "▸ ") + "项目要求" + if (!openDir) (if (dir.isBlank()) " · 可选" else "：" + dir.lineSequence().first().take(24)) else "",
                style = MaterialTheme.typography.titleSmall, modifier = Modifier.fillMaxWidth().clickable { openDir = !openDir })
            if (openDir) {
                Text("填写目标、要求、风格、不可修改的内容和已确定的事项。AI 每次修改前都会先参照此处。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(dir, { dir = it; FocusBench.setDirection(c, it) }, Modifier.fillMaxWidth(), minLines = 2,
                    shape = RoundedCornerShape(14.dp), placeholder = { Text("例如：面向小学生；深色风格；存档格式不可更改") })
            }
        }

        // 台面
        FdsCard {
            Text((if (openDesk) "▾ " else "▸ ") + "项目文件（${files.size}）", style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.fillMaxWidth().clickable { openDesk = !openDesk })
            if (openDesk) {
            if (files.isEmpty()) Text("添加项目文件，或直接向 AI 描述需求。导入的原件会自动备份。", style = MaterialTheme.typography.bodySmall)
            if (sel.isEmpty() && files.isNotEmpty()) sel = FocusBench.rel(c, files.firstOrNull { FocusBench.isText(it) } ?: files.first())
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                // 台面最外层的文件（AI 新做的清单、对比图等）排最前
                for (f in files.sortedBy { FocusBench.rel(c, it).count { ch -> ch == '/' } }.take(80)) {
                    val n = FocusBench.rel(c, f)
                    Text(n, modifier = Modifier.clip(Round.small)
                        .background(if (n == sel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { sel = if (sel == n) "" else n }.padding(horizontal = 10.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelMedium)
                }
            }
            // 1.9.19：台上有对比图就先放出来
            val pv = File(FocusBench.root(c), "preview.png")
            val pvBmp = remember(tick, running) { if (pv.isFile) try { android.graphics.BitmapFactory.decodeFile(pv.path) } catch (e: Throwable) { null } else null }
            if (pvBmp != null) {
                ZoomImage(pvBmp, "对比图", Modifier.fillMaxWidth().clip(Round.small))
                Text("点击图片全屏查看", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val cur = files.firstOrNull { FocusBench.rel(c, it) == sel }
            if (cur != null && cur.extension.lowercase() == "png") {
                val bmp = remember(sel, tick, running) { try { android.graphics.BitmapFactory.decodeFile(cur.path) } catch (e: Throwable) { null } }
                if (bmp != null) ZoomImage(bmp, cur.name,
                    Modifier.fillMaxWidth().height(200.dp).clip(Round.small).background(Color(0xFF282C34)))
            } else if (cur != null) {
                val text = remember(sel, tick, running) { if (FocusBench.isText(cur)) cur.readLines().take(300).withIndex().joinToString("\n") { (i, l) -> "${i + 1}  $l" } else "（非文本文件，约 ${cur.length() / 1024} KB）" }
                // 长文件在自己的框里滚，不把整页撑长
                Text(text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).clip(Round.small).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                        .verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(10.dp))
            }
            }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                TextButton(enabled = !running, onClick = { err = ""; pick.launch(arrayOf("*/*")) }) { Text("+ 添加文件") }
                if (files.isNotEmpty()) TextButton(enabled = !running, onClick = {
                    if (sure == "restore") { FocusBench.restoreAll(c); sure = ""; tick++ } else sure = "restore"
                }) { Text(if (sure == "restore") "确认还原为原件？" else "还原为原件") }
                if (files.isNotEmpty()) TextButton(enabled = !running, onClick = {
                    if (sure == "clear") { FocusBench.clear(c); sure = ""; sel = ""; tick++ } else sure = "clear"
                }) { Text(if (sure == "clear") "确认清空台面？" else "清空台面") }
            }
            // 1.9.27：选中的文件一键存到手机，不用求 AI
            val curFile = files.firstOrNull { FocusBench.rel(c, it) == sel }
            if (curFile != null) TextButton(enabled = !running, onClick = { saving = curFile.path; saveOne.launch(curFile.name) }) { Text("把「" + curFile.name.take(24) + "」保存到手机") }
            for (pk in remember(tick) { FocusBench.packs(c) }) TextButton(enabled = !running, onClick = { packing = pk; saveTo.launch(pk) }) { Text("打包保存到手机：$pk") }
            if (err.isNotEmpty()) Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }

        // 这一轮的改动
        if (changes.isNotEmpty()) FdsCard {
            val total = remember(changes) { changes.values.sumOf { FocusBench.hunks(it).size } }
            val confirmRound = rememberConfirm()
            fun applyRound() {
                val current = changes
                val selections = rejected.toMap()
                val removed = selections.values.sumOf { it.size }
                confirmRound.ask("应用本轮修改？", "保留 ${total - removed} 处，撤回 $removed 处。未标记「不保留」的修改也会保留。") {
                    if (changes != current) {
                        err = "本轮改动已变化，请重新查看后确认。"
                    } else {
                        for ((name, ops) in current) FocusBench.settle(c, name, ops, selections[name] ?: emptySet())
                        FocusBench.endRound(c); tick++
                    }
                }
            }
            Text((if (openChg) "▾ " else "▸ ") + "本轮改动（$total 处）", style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.fillMaxWidth().clickable { openChg = !openChg })
            Row {
                Button(onClick = { applyRound() }) { Text(if (rejected.values.any { it.isNotEmpty() }) "应用选择" else "保留全部 $total 处") }
                TextButton(onClick = { openChg = !openChg }) { Text(if (openChg) "收起" else "逐项查看") }
            }
            if (openChg) {
            Text("红色为删除，绿色为新增。可展开所有改动；未标记「不保留」的修改会在应用时保留。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            for ((name, ops) in changes) {
                val hs = remember(ops) { FocusBench.hunks(ops) }
                Text(name + " · ${hs.size} 处", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                val showAllHunks = expandedHunks[name] == true
                for (h in if (showAllHunks) hs else hs.take(40)) {
                    val no = h.index in (rejected[name] ?: emptySet())
                    Column(Modifier.fillMaxWidth().clip(Round.small).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)).padding(6.dp)) {
                        var fullHunk by remember(name, h.index, changes) { mutableStateOf(false) }
                        for (o in if (fullHunk) h.ops else h.ops.take(30)) Text((if (o.type == 1) "− " else "+ ") + o.text, fontFamily = FontFamily.Monospace, fontSize = 12.sp,
                            color = if (o.type == 1) Color(0xFFE57373) else Color(0xFF81C784),
                            modifier = Modifier.horizontalScroll(rememberScrollState()))
                        if (h.ops.size > 30) TextButton(onClick = { fullHunk = !fullHunk }) {
                            Text(if (fullHunk) "收起" else "查看其余 ${h.ops.size - 30} 行")
                        }
                        Row {
                            TextButton(onClick = { rejected[name] = (rejected[name] ?: emptySet()) - h.index }) { Text(if (!no) "✓ 保留" else "保留") }
                            TextButton(onClick = { rejected[name] = (rejected[name] ?: emptySet()) + h.index }) { Text(if (no) "✓ 不保留" else "不保留") }
                        }
                    }
                }
                if (hs.size > 40) TextButton(onClick = { expandedHunks[name] = !showAllHunks }) {
                    Text(if (showAllHunks) "仅显示前 40 处" else "查看剩余 ${hs.size - 40} 处改动")
                }
            }
            Button(onClick = { applyRound() }) { Text("应用选择") }
            }
        }

        // 协作区
        FdsCard {
            Text("与 AI 协作修改", style = MaterialTheme.typography.titleSmall)
            // 台上的 AI：点一下开/关，长按（点「…」）换模型
            val vault = remember { app.fds.core.ai.KeyVault(c) }
            val models = remember { listOf("" to "默认") + app.fds.core.ai.Providers.ALL.filter { it.id != app.fds.core.ai.Providers.CUSTOM && vault.hasKey(app.fds.core.ai.Providers.slot(it.id)) }.map { it.id to it.name } }
            val now = FocusBench.roleOf(lastTask)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((k, r) in roles.withIndex()) {
                    var menu by remember { mutableStateOf(false) }
                    androidx.compose.foundation.layout.Box {
                        Text((if (running && now == r.name) "▸ " else if (r.on) "✓ " else "") + r.name +
                            (models.firstOrNull { it.first == r.provider && r.provider.isNotEmpty() }?.let { " · " + it.second } ?: ""),
                            modifier = Modifier.clip(Round.small)
                                .background(if (r.on) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant)
                                .clickable { menu = true }.padding(horizontal = 10.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.labelMedium)
                        androidx.compose.material3.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            Text(r.duty.take(60), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                            if (r.name != "主力") androidx.compose.material3.DropdownMenuItem(text = { Text(if (r.on) "停用" else "启用") }, onClick = {
                                roles = roles.toMutableList().also { it[k] = FocusBench.Role(r.name, r.duty, !r.on, r.provider) }; FocusBench.saveRoles(c, roles); menu = false })
                            for ((id, nm) in models) androidx.compose.material3.DropdownMenuItem(text = { Text("使用：$nm" + if (id == r.provider) " ✓" else "") }, onClick = {
                                roles = roles.toMutableList().also { it[k] = FocusBench.Role(r.name, r.duty, r.on, id) }; FocusBench.saveRoles(c, roles); menu = false })
                            if (k >= 3) androidx.compose.material3.DropdownMenuItem(text = { Text("移除该角色") }, onClick = {
                                roles = roles.filterIndexed { i, _ -> i != k }; FocusBench.saveRoles(c, roles); menu = false })
                        }
                    }
                }
                Text("+ 添加角色", modifier = Modifier.clip(Round.small).clickable { addingRole = true }.padding(horizontal = 10.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            if (addingRole) {
                var nm by remember { mutableStateOf("") }
                var dt by remember { mutableStateOf("") }
                OutlinedTextField(nm, { nm = it.take(8) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("角色名称，例如：翻译") })
                OutlinedTextField(dt, { dt = it.take(120) }, Modifier.fillMaxWidth(), label = { Text("角色分工，例如：将界面文字翻译为英文") })
                Row {
                    TextButton(enabled = nm.isNotBlank() && dt.isNotBlank() && roles.none { it.name == nm.trim() }, onClick = {
                        roles = roles + FocusBench.Role(nm.trim(), dt.trim(), true); FocusBench.saveRoles(c, roles); addingRole = false
                    }) { Text("添加") }
                    TextButton(onClick = { addingRole = false }) { Text("取消") }
                }
            }
            Text("主力先执行，其他已启用的角色依次处理。参谋按需提供建议。", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (running) {
                ThoughtTimeline()
            } else if (answer.isNotEmpty()) {
                ThoughtTimeline(done = true)
                AnswerText(answer, 10)
            }
        }
        } // 滚动内容结束；聊天输入与执行控制始终固定在底部。
        Surface(color = MaterialTheme.colorScheme.surface, tonalElevation = 2.dp) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (running) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("AI 正在处理项目", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onStop) { Text("停止任务", color = MaterialTheme.colorScheme.error) }
                }
                OutlinedTextField(msg, { msg = it }, Modifier.fillMaxWidth(), minLines = 1, maxLines = 4,
                    shape = RoundedCornerShape(16.dp), placeholder = { Text("输入下一步的修改要求…") })
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = msg.isNotBlank() && !running, modifier = Modifier.weight(1f), onClick = {
                        val main = roles.firstOrNull { it.name == "主力" } ?: FocusBench.DEFAULT_ROLES[0]
                        userMsg = msg.trim(); queue = FocusBench.followers(roles).map { it.name }; msg = ""
                        scope.launch {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { try { FocusBench.snapshot(c) } catch (e: Throwable) { } }
                            onRun(FocusBench.rolePrompt(c, main, userMsg), main.provider)
                        }
                    }) { Text("提交给 AI") }
                    if (roles.any { it.name == "参谋" && it.on }) app.fds.OutlinedButton(enabled = !running, onClick = {
                        val r = roles.first { it.name == "参谋" }
                        userMsg = msg.trim().ifEmpty { "看看台上这件东西，给我几个改进方向" }; queue = emptyList()
                        onRun(FocusBench.rolePrompt(c, r, userMsg), r.provider); msg = ""
                    }) { Text("参谋建议") }
                }
            }
        }
    }
    LaunchedEffect(running) {
        tick++
        // 主力做完，轮到下一位（检查员等）自动上场；用户点了停就不接着做
        if (!running && mine && queue.isNotEmpty() && !answer0.contains("已停止") && !answer0.contains("已停止")) {
            // 1.9.27：主力这轮没改台上的东西（只是聊天、导出、给方案），检查员就不用上场
            val changed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { try { FocusBench.changes(c).isNotEmpty() } catch (e: Throwable) { false } }
            if (!changed) { queue = emptyList(); return@LaunchedEffect }
            val next = roles.firstOrNull { it.name == queue.first() }
            queue = queue.drop(1)
            if (next != null) { kotlinx.coroutines.delay(800); onRun(FocusBench.rolePrompt(c, next, userMsg), next.provider) }
        }
    }
}
