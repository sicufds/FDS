package app.fds.core.pytask

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fds.LocalSkin
import app.fds.Round
import app.fds.SkinButton
import app.fds.SkinCard
import app.fds.SkinItem
import app.fds.SkinLink
import app.fds.SkinPage
import app.fds.SkinSection
import app.fds.SkinText
import app.fds.Type
import app.fds.Workspaces
import app.fds.core.isolation.PyBox
import app.fds.tools.device.PySandbox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val LOG_PAGE = 30_000
private val MONO = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
private const val SAMPLE = "import fds\n\n# 读取输入：with fds.open_input('input1') as f: data = f.read()\n# 写出文件：with fds.open_output('结果.txt') as f: f.write('内容'.encode())\n\nprint('任务已开始')\nfds.result({'完成': True})\n"

internal fun bytes(n: Long): String = if (n < 1024) "$n B" else if (n < 1 shl 20) "%.1f KB".format(n / 1024.0) else if (n < 1L shl 30) "%.1f MB".format(n / 1048576.0) else "%.2f GB".format(n / 1073741824.0)
private fun span(ms: Long): String = if (ms < 60_000) "%.1f 秒".format(ms / 1000.0) else "${ms / 60_000} 分 ${ms / 1000 % 60} 秒"

/** 一行话说清楚现在怎样：状态、进度、用时。 */
private fun line(t: PyTask): String = listOfNotNull(t.state.label, if (t.state.over) null else t.total?.let { "${(t.done * 100 / it).toInt().coerceIn(0, 100)}%" }, t.stage.ifEmpty { null }.takeIf { !t.state.over }, if (t.startedAt > 0) span(t.ranMs(System.currentTimeMillis())) else null).joinToString(" · ")

/** 行动页：有任务在运行或排队时才出现。 */
@Composable
internal fun RunningPyTasks() {
    val c = LocalContext.current; PyTasks.tick; val l = PyTasks.active; var open by remember { mutableStateOf<String?>(null) }
    // 打开的详情留到用户自己返回：最后一个任务结束时，结果就在这一页上
    if (l.isNotEmpty()) SkinSection("Python 任务") { SkinCard { l.forEachIndexed { n, t -> SkinLink(t.title, line(t), first = n == 0) { open = t.id } } } }
    open?.let { TaskPage(it, { open = null }) }
}

/** Python 工作台：新建、查看和停止任务。和智能体用的是同一份任务记录。 */
@Composable
internal fun PyWorkbench(onBack: () -> Unit) {
    val c = LocalContext.current; val tick = PyTasks.tick; var again by remember { mutableIntStateOf(0) }; val list = remember(tick, again) { PyTasks.store(c).all() }
    var open by remember { mutableStateOf<String?>(null) }; var fresh by remember { mutableStateOf<PyDraft?>(null) }; val ok = PyBox.maybe && PyBox.interactive != false
    SkinPage("Python 工作台", onBack, bottom = { SkinButton("新建任务", Modifier.fillMaxWidth(), enabled = ok) { fresh = PyDraft() } }) {
        Text(if (ok) "代码在系统提供的隔离环境中运行：不能联网，不能操作手机，仅能读取所选文件。切换应用后任务继续运行，进度在通知栏显示。" else PySandbox.TOO_OLD_LIVE, Modifier.padding(top = 4.dp, bottom = 16.dp), style = Type.body)
        if (list.isEmpty()) Text("暂无任务。可在此新建，也可由智能体提交。", style = Type.body)
        else SkinCard { list.forEachIndexed { n, t -> SkinLink(t.title, line(t), if (t.owner == ME) "" else who(c, t.owner), first = n == 0) { open = t.id } } }
        if (list.isNotEmpty()) Text("已结束的任务保留 7 天，最多 ${PyTaskStore.MOST} 个。生成的文件不会自动删除。", Modifier.padding(top = 10.dp), style = Type.small, color = Color(LocalSkin.current.muted))
        SkinSection("运行环境") { SkinCard { SkinItem("Python 3.14.2", "标准库、NumPy、Pillow、openpyxl、pypdf、lz4、msgpack、protobuf、construct", "", true) { } } }
        val all = remember { android.app.ActivityManager.MemoryInfo().also { c.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it) }.totalMem }; var memory by remember { mutableIntStateOf(PyBox.memory(c)) }
        SkinSection("内存上限", "单次运行最多使用的内存，对智能体运行的 Python 代码同样有效，下次运行时生效。") {
            app.fds.SkinChips(PyBox.MEMORY.map { it to PyBox.memoryText(it) }, memory) { PyBox.setMemory(c, it); memory = PyBox.memory(c) }
            Text("本机内存共 ${bytes(all)}。" + if (memory * 1048576L > all / 4) "当前上限较高，内存不足时系统可能关闭其他应用或中断任务。" else "", Modifier.padding(top = 8.dp), style = Type.small, color = Color(if (memory * 1048576L > all / 4) LocalSkin.current.blocked else LocalSkin.current.muted))
        }
    }
    open?.let { id -> TaskPage(id, { open = null; again++ }) { fresh = it; open = null } }
    fresh?.let { EditPage(it, { fresh = null }) { id -> fresh = null; open = id } }
}

private const val ME = PyTasks.USER
/** 工作区还能放多少：工作区自己的上限和手机剩余空间，取小的。 */
private fun left(c: Context): Long = minOf(app.fds.tools.files.DataFiles.MAX_TOTAL - Workspaces.withAgent(Workspaces.MAIN) { app.fds.tools.files.DataFiles.total(c) }, c.filesDir.usableSpace - PyBroker.SPARE).coerceAtLeast(0)
private fun who(c: Context, owner: String) = try { app.fds.OnBehalf.name(c, owner) } catch (_: Exception) { null } ?: if (owner.startsWith("ext:")) "外部智能体" else "智能体"

/** 编辑中的任务。inputs：别名 → 来源。 */
internal class PyDraft(val title: String = "", val code: String = SAMPLE, val inputs: List<Pair<String, String>> = emptyList(), val outputs: String = "", val minutes: Int = 2)

@Composable
private fun EditPage(d: PyDraft, onBack: () -> Unit, onStart: (String) -> Unit) {
    val c = LocalContext.current; val s = LocalSkin.current; val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(d.title) }; var code by remember { mutableStateOf(d.code) }; val inputs = remember { mutableStateListOf<Pair<String, String>>().also { it.addAll(d.inputs) } }
    var outputs by remember { mutableStateOf(d.outputs) }; var minutes by remember { mutableIntStateOf(d.minutes) }; var msg by remember { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }
    /** 正在为哪个名称选文件；空 = 新增一个。 */
    var slot by remember { mutableStateOf<String?>(null) }; var spare by remember { mutableStateOf<String?>(null) }; var room by remember { mutableStateOf("") }; val missing = inputs.count { it.second.isEmpty() }
    LaunchedEffect(inputs.toList(), spare) { room = withContext(Dispatchers.IO) { try { left(c).let { "工作区还可存放 ${bytes(it)}" } } catch (_: Exception) { "" } } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) { busy = true; msg = "正在导入文件"
        scope.launch { msg = withContext(Dispatchers.IO) { try {
            val name = c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty().also { _ -> val size = c.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null } ?: 0L; val free = left(c)
                if (size > free) throw java.io.IOException("文件大小为 ${bytes(size)}，工作区仅可再存放 ${bytes(free)}。请先清理工作区") }.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim('.', ' ').ifEmpty { "input" }.takeLast(80)
            val dir = File(Workspaces.rootFor(c, Workspaces.MAIN), "files/python/输入").apply { mkdirs() }; var f = File(dir, name); var n = 2; while (f.exists()) f = File(dir, (n++).toString() + "_" + name); val part = File(dir, "." + f.name + ".part")
            try { c.contentResolver.openInputStream(uri)!!.use { i -> part.outputStream().use { i.copyTo(it, 1 shl 16) } }; check(part.renameTo(f)) } finally { part.delete() }
            var k = inputs.size + 1; while (inputs.any { it.first == "input$k" }) k++; val path = "files/python/输入/" + f.name
            withContext(Dispatchers.Main) { val at = inputs.indexOfFirst { it.first == slot }; if (at >= 0) inputs[at] = inputs[at].first to path else inputs.add("input$k" to path) }; "" } catch (e: Exception) { "文件未导入：" + (e.message ?: "无法读取").take(100) } }; busy = false } } }
    SkinPage("新建任务", onBack, bottom = { SkinButton(if (busy) "请稍候" else "运行", Modifier.fillMaxWidth(), enabled = !busy && missing == 0 && code.isNotBlank() && code.length <= PyTasks.CODE_MAX) { busy = true; msg = ""
        scope.launch { val r = withContext(Dispatchers.IO) { try { Workspaces.withAgent(Workspaces.MAIN) { app.fds.tools.files.FsScope.asUser { PyTasks.start(c, PyTasks.Spec(ME, title, "", code, inputs.toList(), outputs.split('\n', '，', ',').map { it.trim() }.filter { it.isNotEmpty() }, minutes * 60_000L, PyTasks.QUOTA_MAX)).first.id to "" } } } catch (e: Exception) { null to (e.message ?: "任务未能提交") } }
            busy = false; if (r.first != null) onStart(r.first!!) else msg = r.second } } }) {
        if (msg.isNotEmpty()) Text(msg, Modifier.padding(top = 4.dp, bottom = 12.dp), style = Type.body)
        if (missing > 0) Text("还有 $missing 个文件未选择。原任务由智能体提交，其文件权限不沿用，请在下方重新选择。", Modifier.padding(top = 4.dp, bottom = 12.dp), style = Type.body)
        OutlinedTextField(title, { title = it.replace("\n", "").take(60) }, Modifier.fillMaxWidth(), label = { Text("名称（可不填）") }, singleLine = true)
        SkinSection("代码") {
            // 超长也照样放进来、不让运行：以前悄悄不收，运行的还是旧代码
            if (code.length > PyTasks.CODE_MAX) Text("代码共 ${code.length} 字，超过 ${PyTasks.CODE_MAX} 字的上限，无法运行。请删减后再运行。", Modifier.padding(bottom = 8.dp), style = Type.body, color = Color(s.blocked))
            else if (code.length > PyTasks.CODE_MAX * 9 / 10) Text("${code.length} / ${PyTasks.CODE_MAX} 字", Modifier.padding(bottom = 8.dp), style = Type.body, color = Color(s.muted))
            BasicTextField(code, { code = it }, Modifier.fillMaxWidth().clip(Round.small).background(Color(s.card)).border(1.dp, Color(s.line), Round.small).padding(14.dp).heightIn(min = 240.dp).horizontalScroll(rememberScrollState()),
                textStyle = MONO.copy(color = Color(s.ink)), cursorBrush = SolidColor(Color(s.primary)), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false))
        }
        SkinSection("可读取的文件", "代码中使用 fds.open_input('名称') 读取，仅能读取此处列出的文件。") { SkinCard {
            inputs.toList().forEachIndexed { n, (a, p) -> if (p.isEmpty()) SkinLink(a, "请选择文件", first = n == 0) { if (!busy) { slot = a; pick.launch(arrayOf("*/*")) } } else SkinItem(a, p.substringAfterLast('/'), "移除", n == 0) { inputs.remove(a to p); if (p.startsWith("files/python/输入/")) spare = p } }
            SkinLink("添加文件", if (inputs.size >= PyTasks.INPUTS_MAX) "已达 ${PyTasks.INPUTS_MAX} 个上限，请先移除一个" else "文件将复制到工作区", first = inputs.isEmpty()) { if (!busy && inputs.size < PyTasks.INPUTS_MAX) { slot = null; pick.launch(arrayOf("*/*")) } }
        }
            if (room.isNotEmpty()) Text(room, Modifier.padding(top = 8.dp), style = Type.small, color = Color(s.muted))
            spare?.let { p -> Text("已从清单中移除「${p.substringAfterLast('/')}」，工作区中的副本仍然保留。", Modifier.padding(top = 8.dp), style = Type.small, color = Color(s.muted))
                SkinText("删除副本", s.blocked) { spare = null; scope.launch { msg = withContext(Dispatchers.IO) { if (PyTasks.using(p)) "该副本仍被其他任务使用，未删除" else if (File(Workspaces.rootFor(c, Workspaces.MAIN), p).delete()) "副本已删除" else "副本未能删除" } } } }
        }
        SkinSection("要生成的文件") { OutlinedTextField(outputs, { outputs = it.take(2000) }, Modifier.fillMaxWidth(), label = { Text("文件名，每行一个（不生成文件则留空）") }) }
        SkinSection("最长运行时间") { app.fds.SkinChips(listOf(2 to "2 分钟", 10 to "10 分钟", 30 to "30 分钟"), minutes) { minutes = it } }
    }
}

@Composable
private fun TaskPage(id: String, onBack: () -> Unit, onCopy: ((PyDraft) -> Unit)? = null) {
    val c = LocalContext.current; val s = LocalSkin.current; val scope = rememberCoroutineScope(); val st = PyTasks.store(c); PyTasks.tick; val t = st.get(id)
    LaunchedEffect(t == null) { if (t == null) onBack() }; if (t == null) return
    var log by remember { mutableStateOf("") }; var result by remember { mutableStateOf("") }; var msg by remember { mutableStateOf("") }; var stopping by remember { mutableStateOf(false) }
    /** 日志往前看多少字节；cut = 前面还有没显示的。 */
    var span by remember { mutableIntStateOf(LOG_PAGE) }; var cut by remember { mutableStateOf(false) }; val confirm = app.fds.rememberConfirm()
    LaunchedEffect(id, t.state, span) { while (true) { val (a, b) = withContext(Dispatchers.IO) { val l = st.log(id); val p = l.page(maxOf(0, l.end() - span), span); cut = p.from > l.first(); p.text to (try { File(st.home(id), "result.json").takeIf { t.state == PyState.SUCCEEDED && it.isFile }?.readText().orEmpty().let { x -> if (x.startsWith("{")) org.json.JSONObject(x).toString(2) else x } } catch (_: Exception) { "" }) }; log = a; result = b; if (t.state.over) break; delay(700) } }
    var saving by remember { mutableStateOf<PyOutput?>(null) }
    val keep = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri -> val f = saving; if (uri != null && f != null) scope.launch { msg = withContext(Dispatchers.IO) { try { c.contentResolver.openOutputStream(uri, "wt")!!.use { o -> File(t.root, f.path).inputStream().use { it.copyTo(o, 1 shl 16) } }; "已保存「${f.name}」" } catch (e: Exception) { "未保存：" + (e.message ?: "").take(100) } } } }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri -> if (uri != null) scope.launch { msg = withContext(Dispatchers.IO) { try { c.contentResolver.openOutputStream(uri, "wt")!!.use { o -> st.log(id).copyTo(o) }; "日志已导出" } catch (e: Exception) { "未导出：" + (e.message ?: "").take(100) } } } }
    val copy = { label: String, text: String -> (c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("FDS", text)); msg = "已复制$label" }
    SkinPage(t.title, onBack, bottom = { Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (!t.state.over) SkinButton(if (stopping || t.state == PyState.CANCELLING) "正在停止" else "停止", Modifier.weight(1f), enabled = t.state != PyState.CANCELLING) { stopping = true; scope.launch(Dispatchers.IO) { PyTasks.stop(c, id) } }
        else { if (t.resumable) SkinButton("从检查点继续", Modifier.weight(1f)) { stopping = false; scope.launch { msg = withContext(Dispatchers.IO) { try { app.fds.tools.files.FsScope.asUser { PyTasks.resume(c, id) }; "" } catch (e: Exception) { e.message ?: "未能继续" } } } }
            if (onCopy != null) SkinButton("修改并重新运行", Modifier.weight(1f), filled = !t.resumable) { onCopy(PyDraft(t.title, st.code(id), t.inputs.map { it.alias to (if (t.owner == ME) it.source else "") }, t.outputs.joinToString("\n"), (t.wallMs / 60_000).toInt().coerceIn(2, 30).let { m -> listOf(2, 10, 30).first { it >= m } })) } }
    } }) {
        Text(line(t), Modifier.padding(top = 4.dp), style = Type.strong)
        val ahead = PyTasks.ahead(t)
        Text(listOfNotNull(if (t.state == PyState.QUEUED) "前面还有 $ahead 个任务" else null, if (t.owner == ME) null else "由${who(c, t.owner)}提交", if (t.read > 0) "已读取 ${bytes(t.read)}" else null, if (t.written > 0) "已写出 ${bytes(t.written)}" else null).joinToString("，"), Modifier.padding(top = 4.dp), style = Type.small, color = Color(s.muted))
        if (!t.state.over && !PyTaskService.protectedNow) Text("后台保护未生效，切换应用后任务可能被系统中断。请保持 FDS 在前台。", Modifier.padding(top = 8.dp), style = Type.small, color = Color(s.blocked))
        t.fault?.let { f -> SkinSection("原因") { Text(listOf(f.message, listOf(f.where, f.line).filter { it.isNotEmpty() }.joinToString("：")).filter { it.isNotEmpty() }.joinToString("\n"), style = Type.body); Spacer(Modifier.height(6.dp)); SkinText("复制错误信息") { copy("错误信息", f.code + "\n" + f.message + "\n" + f.where + " " + f.line) } } }
        if (msg.isNotEmpty()) Text(msg, Modifier.padding(top = 10.dp), style = Type.small, color = Color(s.muted))
        if (t.files.isNotEmpty()) SkinSection("生成的文件", "位于工作区 files/python/${t.id}/") { SkinCard { t.files.forEachIndexed { n, f -> SkinItem(f.name, bytes(f.bytes), "保存到手机", n == 0) { saving = f; keep.launch(f.name) } } } }
        if (result.isNotEmpty()) Panel("结果", result) { copy("结果", result) }
        if (log.isNotEmpty()) { Panel("运行日志", log, if (cut) "复制当前显示的部分" else "复制") { copy("日志", log) }
            if (cut) SkinText("查看更早的日志") { span += LOG_PAGE }
            SkinText("导出日志") { export.launch("日志_${t.id}.txt") } }
        SkinSection("任务内容") { SkinCard { SkinItem("读取的文件", if (t.inputs.isEmpty()) "无" else t.inputs.joinToString("、") { it.source }, "", true) { }; SkinItem("代码", "${remember(id) { st.code(id).lines().size }} 行", "复制") { copy("代码", st.code(id)) } } }
        if (t.state.over) { Spacer(Modifier.height(16.dp)); SkinText("删除任务记录（释放 ${bytes(remember(t.endedAt) { st.home(id).walkTopDown().filter { it.isFile }.sumOf { it.length() } })}）", s.blocked) {
            val gone = { PyTasks.remove(c, id); onBack() }
            if (t.resumable) confirm.ask("删除任务记录？", "该任务可从检查点继续。删除后，代码、日志和检查点将一并清除，无法继续运行。已生成的文件不受影响。") { gone() } else gone() } }
    }
}

@Composable
private fun Panel(title: String, text: String, label: String = "复制", onCopy: () -> Unit) { val s = LocalSkin.current
    SkinSection(title) { Column(Modifier.fillMaxWidth().clip(Round.small).background(Color(s.card)).border(1.dp, Color(s.line), Round.small).padding(14.dp)) { SelectionContainer { Text(text, style = MONO, color = Color(s.ink)) } }; Spacer(Modifier.height(6.dp)); SkinText(if (label == "复制") "复制$title" else label, onClick = onCopy) } }
