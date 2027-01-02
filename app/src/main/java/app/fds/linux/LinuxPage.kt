package app.fds.linux

import android.content.Context
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.fds.LocalSkin
import app.fds.Round
import app.fds.SkinButton
import app.fds.SkinCard
import app.fds.SkinItem
import app.fds.SkinLink
import app.fds.SkinPage
import app.fds.SkinSection
import app.fds.TermLook
import app.fds.Type
import app.fds.net.Downloads
import app.fds.net.PhoneSave
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun human(n: Long) = if (n < 1L shl 20) "${n shr 10} KB" else if (n < 1L shl 30) "${n shr 20} MB" else "%.1f GB".format(n / 1073741824.0)

/** 工具页上的一句话。 */
internal fun linuxSummary(c: Context) = if (LinuxBox.ready(c)) "Ubuntu，可编译、反编译和签名" else "隔离的 Ubuntu，需下载后使用"

/** Linux 环境：安装、添加工具、终端、文件进出、删除。 */
@Composable
internal fun LinuxPage(onBack: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope(); val s = LocalSkin.current; val phase = LinuxBox.phase; val tick = LinuxBox.tick
    var terminal by remember { mutableStateOf(false) }; var ask by remember { mutableStateOf(false) }; var size by remember { mutableStateOf("") }; var msg by remember { mutableStateOf("") }; var moving by remember { mutableStateOf(false) }
    var have by remember { mutableStateOf<Set<LinuxBox.Pack>>(emptySet()) }; var adding by remember { mutableIntStateOf(0) }; var files by remember { mutableStateOf<List<String>>(emptyList()) }; var again by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { LinuxBox.refresh(c) } }
    LaunchedEffect(phase, tick, again) { if (phase != LinuxBox.Phase.READY) return@LaunchedEffect
        withContext(Dispatchers.IO) { size = human(LinuxBox.size(c)); try {
            val j = LinuxBox.look(c, LinuxBox.Pack.values().joinToString("; ") { p -> "command -v ${p.probe} > /dev/null && [ \$(command -v ${p.probe} | wc -l) = ${p.probe.split(' ').size} ] && echo P:${p.name}" } + "; cd /work && find . -mindepth 1 -maxdepth 1 -printf 'F:%f\\n' | sort | head -60")
            have = LinuxBox.Pack.values().filter { "P:" + it.name in j.lines() }.toSet(); files = j.lines().filter { it.startsWith("F:") }.map { it.substring(2) } } catch (e: Exception) { msg = e.message.orEmpty() } } }
    fun move(what: String, f: () -> String) { if (moving) return; moving = true; msg = what; scope.launch { msg = withContext(Dispatchers.IO) { try { f() } catch (e: Exception) { "未完成：" + (e.message ?: e.javaClass.simpleName) } }; moving = false; again++ } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) move("正在导入") {
        val name = c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty().replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim('.', ' ').ifEmpty { "文件" }
        val t = File(c.cacheDir, "linux-in-" + System.nanoTime()); try { (c.contentResolver.openInputStream(uri) ?: throw java.io.IOException("无法读取所选文件")).use { i -> t.outputStream().use { i.copyTo(it, 1 shl 16) } }; LinuxBox.send(c, t, name, "/work"); "已导入 /work/$name" } finally { t.delete() } } }

    SkinPage("Linux 环境", onBack) {
        Text("独立运行的 Ubuntu，用于编译、反编译和签名等工作。其中的程序在系统隔离的进程中运行，可以联网，无法访问手机中的文件、应用和 FDS 的数据。智能体在其中不受限制。", Modifier.padding(bottom = 14.dp), style = Type.body)
        if (phase != LinuxBox.Phase.READY) SkinCard { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val i = LinuxBox.download; val moving = LinuxBox.busy
            Text(when (phase) { LinuxBox.Phase.ABSENT -> "尚未安装"; LinuxBox.Phase.DOWNLOADING -> "正在下载系统镜像"; LinuxBox.Phase.UNPACKING -> "正在展开"; LinuxBox.Phase.SETTING_UP -> "正在安装常用工具"; else -> if (moving) "正在处理" else "安装未完成" }, style = Type.bodyStrong)
            Text(LinuxBox.note.ifEmpty { if (phase == LinuxBox.Phase.ABSENT) "下载约 120 MB，安装后约占用 500 MB，需要至少 1.5 GB 可用空间。建议使用 Wi-Fi。" else "已完成的部分予以保留。" }, style = Type.small, color = Color(s.muted))
            if (!moving) { SkinButton(if (phase == LinuxBox.Phase.ABSENT) "下载并安装" else "继续安装", Modifier.fillMaxWidth()) { LinuxBox.install(c) }; if (phase != LinuxBox.Phase.ABSENT) SkinButton("删除", Modifier.fillMaxWidth(), filled = false) { ask = true } }
            else if (i?.phase == Downloads.Phase.RUN) SkinButton("暂停下载", Modifier.fillMaxWidth(), filled = false) { Downloads.pause(i.id) }
        } }
        else {
            SkinCard { SkinLink("终端", "输入命令，查看输出", first = true) { terminal = true }; SkinItem("Ubuntu ${LinuxBox.IMAGE}", listOf(size.ifEmpty { "正在统计占用空间" }, if (LinuxBox.running) "运行中" else "未运行").joinToString(" · "), if (LinuxBox.running) "停止" else "") { scope.launch(Dispatchers.IO) { LinuxBox.stop(); again++ } } }
            if (msg.isNotEmpty()) Text(msg, Modifier.padding(top = 10.dp), style = Type.body)
            val job = LinuxBox.job(adding)
            SkinSection("工具", "按需添加，从 Ubuntu 官方软件源下载。") { SkinCard { LinuxBox.Pack.values().forEachIndexed { n, p -> val now = job?.running == true && job.command.endsWith(p.packages)
                SkinItem(p.title, if (now) "正在安装，可在终端中查看进度" else p.about, if (p in have) "已安装" else if (now) "" else "安装", n == 0) { if (p !in have && job?.running != true) try { adding = LinuxBox.add(c, p).id; msg = "" } catch (e: Exception) { msg = e.message.orEmpty() } } } }
                LaunchedEffect(tick) { if (job != null && !job.running) { if (job.exit != 0) msg = "未安装完成：" + job.text().trim().lines().lastOrNull { it.startsWith("E:") }.orEmpty().ifEmpty { "退出码 ${job.exit}" }; adding = 0 } } }
            SkinSection("文件", "环境中 /work 文件夹的内容。点击「存到手机」保存至「下载/FDS」。") {
                if (files.isNotEmpty()) SkinCard { files.forEachIndexed { n, f -> SkinItem(f, "/work/$f", "存到手机", n == 0) { move("正在保存") { save(c, "/work/$f") } } } }
                SkinButton(if (moving) "请稍候" else "导入文件", Modifier.fillMaxWidth().padding(top = 10.dp), enabled = !moving, filled = false) { pick.launch(arrayOf("*/*")) } }
            SkinSection("删除环境") { SkinCard { SkinItem("删除 Linux 环境", "删除其中的系统、工具和全部文件", "删除", true) { ask = true } } }
        }
    }
    if (terminal) LinuxTerminal { terminal = false }
    if (ask) AlertDialog(onDismissRequest = { ask = false }, title = { Text("删除 Linux 环境？") }, text = { Text("其中的系统、工具和全部文件将被删除，无法恢复。需要保留的文件请先存到手机。") },
        confirmButton = { TextButton(onClick = { ask = false; LinuxBox.remove(c) }) { Text("删除") } }, dismissButton = { TextButton(onClick = { ask = false }) { Text("取消") } })
}

/** 环境里的一个文件存到「下载/FDS」；文件夹压成 zip。 */
private fun save(c: Context, path: String): String { val dir = File(c.cacheDir, "linux-out-" + System.nanoTime())
    try { val (f, _) = collect(c, path, dir, dir.also { it.mkdirs() }.usableSpace - (200L shl 20)); val one = if (f.isFile) f else File(dir, f.name + ".zip").also { z -> java.util.zip.ZipOutputStream(z.outputStream().buffered()).use { o -> f.walkTopDown().filter { it.isFile }.forEach { x -> o.putNextEntry(java.util.zip.ZipEntry(f.name + "/" + x.relativeTo(f).path)); x.inputStream().use { it.copyTo(o) }; o.closeEntry() } } }
        return "已保存到「下载/FDS」：" + PhoneSave.put(c, one.name, null, one) } finally { dir.deleteRecursively() } }

/** 终端：一次一条命令，文件夹会记住。正在运行时输入的内容送给那个程序。 */
@Composable
private fun LinuxTerminal(onBack: () -> Unit) {
    val c = LocalContext.current; val s = LocalSkin.current; val scope = rememberCoroutineScope(); val scroll = rememberScrollState()
    var line by rememberSaveable { mutableStateOf("") }; var past by remember { mutableStateOf("") }; var now by remember { mutableStateOf<LinuxBox.Job?>(LinuxBox.all().lastOrNull { it.running && it.owner == LinuxBox.USER }) }; var out by remember { mutableStateOf("") }
    LaunchedEffect(now) { val j = now ?: return@LaunchedEffect; while (true) { val end = !j.running; out = j.text().takeLast(40_000); if (end) break; delay(300) }
        past = (past + show(j) + out.trimEnd() + (if (out.isBlank()) "" else "\n") + (j.trouble?.let { "（$it）\n" } ?: if (j.exit == 0) "" else "（退出码 ${j.exit}）\n")).takeLast(60_000); out = ""; now = null }
    LaunchedEffect(past, out) { delay(30); scroll.scrollTo(scroll.maxValue) }
    fun go() { val t = line; val j = now; if (j != null) { line = ""; scope.launch(Dispatchers.IO) { j.say(t) }; return }; if (t.isBlank()) return; line = ""
        scope.launch { try { now = withContext(Dispatchers.IO) { LinuxBox.run(c, LinuxBox.session(t), "/root", LinuxBox.USER) } } catch (e: Exception) { past += "$ $t\n（${e.message}）\n" } } }
    SkinPage("终端", onBack, scroll = scroll, bottom = { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(line, { line = it }, Modifier.weight(1f), singleLine = true, textStyle = TermLook.type, placeholder = { Text(if (now == null) "输入命令" else "输入内容给正在运行的程序") },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { go() }))
        SkinButton(if (now != null && line.isEmpty()) "停止" else if (now != null) "发送" else "运行") { val j = now; if (j != null && line.isEmpty()) LinuxBox.kill(j) else go() } } }) {
        val body = past + (now?.let { show(it) + out } ?: "")
        SelectionContainer { Text(body.ifEmpty { "这里是独立的 Ubuntu，不是手机系统的终端。\n\n安装软件：apt-get install -y 名称\n导入的文件位于 /work\n不支持 vim 等全屏程序，编辑文件可使用 sed 或重定向。" }, Modifier.fillMaxWidth().heightIn(min = 320.dp).clip(Round.card).background(TermLook.bg()).border(1.dp, TermLook.edge(s), Round.card).padding(14.dp), style = TermLook.type, color = if (body.isEmpty()) TermLook.muted else TermLook.ink) }
    }
}
private fun show(j: LinuxBox.Job) = "$ " + LinuxBox.typed(j.command) + "\n"
