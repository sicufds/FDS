package app.fds.plugin

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.fds.CageAccess
import app.fds.FdsApp
import app.fds.LocalPluginCard
import app.fds.LocalSkin
import app.fds.OptionalPackage
import app.fds.Pill
import app.fds.PrincipalPage
import app.fds.Principals
import app.fds.ProtectSelf
import app.fds.Round
import app.fds.core.pytask.PyWorkbench
import app.fds.SkinButton
import app.fds.SkinCard
import app.fds.SkinLine
import app.fds.SkinLink
import app.fds.SkinPage
import app.fds.SkinSection
import app.fds.SkinSwitch
import app.fds.SkinTabs
import app.fds.SkinText
import app.fds.Type
import app.fds.mcp.McpBook
import app.fds.mcp.McpPage
import app.fds.modules.ContentArchive
import app.fds.modules.ModuleHost
import app.fds.update.SensitiveConfirm
import app.fds.update.SensitivePolicy
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val MONO = Type.body.copy(fontFamily = FontFamily.Monospace, fontSize = 14.sp, lineHeight = 22.sp)

/** 「插件与扩展」：整页。上面是自己的插件，点「运行」直接用；不常用的各在自己的页里。 */
@Composable
internal fun PluginsPage(onBack: () -> Unit) {
    val c = LocalContext.current; val s = LocalSkin.current; val app = c.applicationContext as FdsApp
    val version by Plugins.changes.collectAsState()
    val list = remember(version) { Plugins.all(c) }
    val blank = remember(version) { list.filter { it.mine && Plugins.code(c, it.id).isBlank() }.map { it.id }.toSet() }
    var open by remember { mutableStateOf<Open?>(null) }
    var guide by remember { mutableStateOf(false) }
    var incoming by remember { mutableStateOf<Incoming?>(null) }
    var side by remember { mutableStateOf("") }          // 打开的附属页：packs / local / model
    var msg by remember { mutableStateOf("") }
    val pick = pickFile({ msg = it }) { incoming = it; msg = "" }
    SkinPage("插件与扩展", onBack, bottom = {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SkinButton("新建插件", Modifier.weight(1f)) { try { open = Open(Plugins.create(c, freeTitle(list)).id, fresh = true); msg = "" } catch (e: Exception) { msg = e.message ?: "新建失败" } }
            SkinButton("导入", Modifier.weight(1f), filled = false) { pick() }
        }
    }) {
        if (msg.isNotEmpty()) Text(msg, Modifier.padding(top = 4.dp, bottom = 12.dp), style = Type.body)
        if (list.isEmpty()) Text("暂无插件。插件是通过代码编写的工具，可自行编写，也可导入 .fdsmod 文件。", Modifier.padding(top = 4.dp, bottom = 16.dp), style = Type.body)
        else SkinCard { list.forEachIndexed { n, p ->
            val running = p.id in PluginConsole.live
            PluginRow(p.manifest.title, if (running) "正在运行" else if (p.id in blank) "没有代码" else p.manifest.summary.ifEmpty { if (p.ai) "智能体编写" else if (p.mine) "本人编写" else "他人编写，未经审核" }, n == 0,
                if (running) "停止" else if (p.id in blank) "编写代码" else if (p.outside) "浮窗" else "运行", !running && p.id !in blank, { open = Open(p.id) }) {
                if (running) app.runner.plugins.stop(p.id) else if (p.outside && p.id !in blank) msg = PluginFloatService.open(c, p.id).orEmpty() else open = Open(p.id, run = p.id !in blank)
            }
        } }
        Spacer(Modifier.height(12.dp))
        SkinCard { SkinLink("插件文档", "从零开始的编写教程", first = true) { guide = true } }
        SkinSection("其他") { SkinCard {
            SkinLink("Python 工作台", "在本机分析文件、处理数据", first = true) { side = "python" }
            SkinLink("资料扩展", "供 AI 参考的资料、范例和提示词") { side = "packs" }
            SkinLink("外部服务", "连接 MCP 服务，供 AI 直接使用其工具", remember(side) { McpBook.list(c).size.let { if (it == 0) "未连接" else "$it 个" } }) { side = "mcp" }
            SkinLink("本地推理", "不联网，在本机运行 GGUF 模型", remember(side) { if (OptionalPackage.LLM.ready(c)) "已安装" else "未安装" }) { side = "local" }
            // 很少有人用到：有插件需要，或者已经装了，才出现
            if (list.any { PluginPermission.MODEL in it.manifest.permissions } || OptionalPackage.MODEL.installed(c)) ModuleLink(who = "有的插件") { side = "model" }
        } }
    }
    open?.let { o -> PluginPage(o.id, { guide = true }, o.run) { open = null; if (o.fresh && Plugins.dropIfUntouched(c, o.id)) msg = "内容为空，未保留插件。" } }
    if (guide) PluginGuide { guide = false }
    when (side) {
        "packs" -> PacksPage { side = "" }
        "python" -> PyWorkbench { side = "" }
        "local" -> SkinPage("本地推理", { side = "" }) {
            Text("不联网，在本机运行 GGUF 模型。该组件需单独下载，可按需安装。", Modifier.padding(top = 4.dp, bottom = 14.dp), style = Type.body)
            SkinCard { LocalPluginCard() }
        }
        "model" -> ModelModulePage { side = "" }
        "mcp" -> McpPage { side = "" }
    }
    incoming?.let { i -> InstallPage(i, { incoming = null }) { id, text -> incoming = null; msg = text; if (id != null) open = Open(id) } }
}

/** 行动页：有插件在跑时才出现，一个一个停。 */
@Composable
internal fun RunningPlugins() {
    val c = LocalContext.current; val live = PluginConsole.live.toList(); if (live.isEmpty()) return
    SkinSection("正在运行的插件") { SkinCard { live.forEachIndexed { n, id -> app.fds.SkinItem(Plugins.get(c, id)?.manifest?.title ?: "插件", PluginConsole.of(id).lines.lastOrNull()?.take(60) ?: "暂无输出", "停止", n == 0) { (c.applicationContext as FdsApp).runner.plugins.stop(id) } } } }
}

/** 正在跑的插件的名字。开始、结束时页面据此刷新。 */
@Composable
internal fun livePlugins(): Set<String> { val c = LocalContext.current; val ids = PluginConsole.live.toList(); return remember(ids) { ids.mapNotNull { Plugins.get(c, it)?.manifest?.title }.toSet() } }

/** 行动页：最近常用的几个，点一下就运行。没用过插件的人看不到。正在跑的列在上面，这里不重复。 */
@Composable
internal fun FrequentPlugins(tick: Int) {
    val c = LocalContext.current; val s = LocalSkin.current; val version by Plugins.changes.collectAsState(); val live = PluginConsole.live.toList()
    val list = remember(version, live, tick) { val all = Plugins.all(c).associateBy { it.id }; PluginUse.top(c, 3, all.keys).mapNotNull { all[it] }.filter { it.id !in live && Plugins.code(c, it.id).isNotBlank() } }
    var open by remember { mutableStateOf<String?>(null) }; var guide by remember { mutableStateOf(false) }; var msg by remember { mutableStateOf("") }
    if (list.isNotEmpty()) SkinSection("常用插件") {
        SkinCard { list.forEachIndexed { n, p -> app.fds.SkinItem(p.manifest.title, if (p.outside) "浮窗" else "", "运行", n == 0) { msg = ""; if (p.outside) msg = PluginFloatService.go(c, p.id).orEmpty() else open = p.id } } }
        if (msg.isNotEmpty()) Text(msg, Modifier.padding(top = 8.dp), style = Type.small, color = Color(s.blocked))
    }
    open?.let { PluginPage(it, { guide = true }, runNow = true) { open = null } }
    if (guide) PluginGuide { guide = false }
}

/** 要看屏幕、点屏幕的插件是用在别的应用里的，默认从浮窗启动。 */
private val Plugins.Plugin.outside get() = PluginPermission.SCREEN in manifest.permissions

/** run：打开后马上运行。fresh：刚新建的，什么都没写就返回时不留下。 */
private class Open(val id: String, val run: Boolean = false, val fresh: Boolean = false)

private fun freeTitle(list: List<Plugins.Plugin>): String { val used = list.map { it.manifest.title }.toSet(); var n = 1; while ("我的插件 $n" in used) n++; return "我的插件 $n" }

/** 选一个 .fdsmod。插件和资料扩展是同一个入口，按里面的内容分开处理。 */
@Composable
private fun pickFile(say: (String) -> Unit, onPlugin: (Incoming) -> Unit): () -> Unit {
    val c = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) try {
            val bytes = c.contentResolver.openInputStream(uri)!!.use { ContentArchive.bounded(it, ContentArchive.MAX) }
            if (PluginPackage.looksLike(bytes)) { val o = PluginPackage.open(bytes); val no = Plugins.problem(c, o); if (no == null) onPlugin(Incoming(bytes, o)) else say(no) }
            else ModuleHost.importFile(c, uri) { say(it) }
        } catch (e: Exception) { say("未导入：" + (e.message ?: "无法打开该文件")) }
    }
    return { pick.launch(arrayOf("*/*")) }
}

/** 整行点开看详情，右边的按钮直接运行。 */
@Composable
private fun PluginRow(title: String, note: String, first: Boolean, action: String, filled: Boolean, onOpen: () -> Unit, onAction: () -> Unit) {
    val s = LocalSkin.current
    if (!first) SkinLine()
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "打开", onClick = onOpen).heightIn(min = 68.dp).padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = Type.bodyStrong, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(note, style = Type.small, color = Color(s.muted), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        SkinButton(action, Modifier.widthIn(min = 84.dp), filled = filled, onClick = onAction)
    }
}

/** 资料扩展：装、启用、看内容、分享、管理作者、自己做，都在这一页。 */
@Composable
private fun PacksPage(onBack: () -> Unit) {
    var make by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf("") }
    var incoming by remember { mutableStateOf<Incoming?>(null) }
    val pick = pickFile({ msg = it }) { incoming = it }
    SkinPage("资料扩展", onBack, bottom = {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SkinButton("制作扩展", Modifier.weight(1f)) { make = true }
            SkinButton("导入", Modifier.weight(1f), filled = false) { pick() }
        }
    }) {
        Text("他人整理的资料、范例和提示词，启用后供 AI 参考。仅含文字，不能操作手机。", Modifier.padding(top = 4.dp), style = Type.body)
        if (msg.isNotEmpty()) Text(msg, Modifier.padding(top = 12.dp), style = Type.bodyStrong)
        Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { app.fds.modules.ModulesV2Section() }
        Column(Modifier.padding(top = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) { app.fds.modules.ModuleTrustSection() }
    }
    if (make) app.fds.modules.ModuleMakerWizard(onClose = { make = false })
    incoming?.let { i -> InstallPage(i, { incoming = null }) { _, text -> incoming = null; msg = text } }
}

internal class Incoming(val bytes: ByteArray, val opened: PluginPackage.Opened)

/** 安装前看清楚：谁写的、要什么权限、代码是什么。 */
@Composable
internal fun InstallPage(i: Incoming, onBack: () -> Unit, onDone: (String?, String) -> Unit) {
    val c = LocalContext.current; val s = LocalSkin.current; val m = i.opened.manifest
    val old = remember(i) { Plugins.get(c, m.id) }
    var code by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var module by remember { mutableStateOf(false) }
    SkinPage(if (old == null) "安装插件" else "更新插件", onBack, bottom = {
        SkinButton(if (busy) "等待确认" else if (old == null) "安装" else "更新至第 ${m.version} 版", Modifier.fillMaxWidth(), enabled = !busy) {
            busy = true; var id: String? = null
            SensitiveConfirm.request(SensitivePolicy.OPTIONAL, c, "安装第三方插件", m.title + "\n" + asks(m).joinToString("\n") { it.first } + "\n每一步仍按信任级别确认。",
                { id = Plugins.install(c, i.bytes).id; if (old == null) "已安装，默认为 Z 级：每一步均需确认。" else "已更新至第 ${m.version} 版。" }) { busy = false; onDone(id, it) }
        }
    }) {
        ProtectSelf()
        Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(m.title, Modifier.weight(1f, fill = false), style = Type.block)
            Pill("未经审核", s.selected, s.ink)
        }
        Text(m.summary, Modifier.padding(top = 6.dp), style = Type.body)
        Text("第 ${m.version} 版，作者指纹 " + i.opened.author.fingerprint.take(16).chunked(4).joinToString(" "), Modifier.padding(top = 6.dp), style = Type.small, color = Color(s.muted))
        Text("FDS 未审核其行为，请仅安装可信来源的插件。", Modifier.padding(top = 12.dp), style = Type.body)
        Asks(m)
        if (PluginPermission.MODEL in m.permissions && !OptionalPackage.MODEL.ready(c)) { Spacer(Modifier.height(10.dp)); SkinCard { ModuleLink(first = true) { module = true } } }
        SkinSection("代码") { SkinCard { SkinLink(if (code) "收起代码" else "查看全部代码", "共 ${i.opened.code.lines().size} 行", first = true, arrow = false) { code = !code } } }
        if (code) CodeView(i.opened.code)
    }
    if (module) ModelModulePage { module = false }
}

/** 模型运行模块的状态，点开去下载。 */
@Composable
private fun ModuleLink(first: Boolean = false, who: String = "这个插件", onOpen: () -> Unit) {
    val c = LocalContext.current; val ready = remember { mutableStateOf(OptionalPackage.MODEL.ready(c)) }; val fresh = remember { mutableStateOf(OptionalPackage.MODEL.fresh(c)) }
    // 从系统的安装界面回来时重新看一眼
    androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused.let { on -> LaunchedEffect(on) { ready.value = OptionalPackage.MODEL.ready(c); fresh.value = OptionalPackage.MODEL.fresh(c) } }
    SkinLink(ModelRunner.NAME, if (fresh.value) "插件需通过该组件在本机运行和训练模型" else if (ready.value) "可运行模型，更新后支持在本机训练" else who + "使用前需先下载", if (fresh.value) "已安装" else if (ready.value) "有更新" else "未安装", first = first) { onOpen() }
}

/** 用到才下载：说清它是什么、多大、能碰到什么，再给下载。 */
@Composable
internal fun ModelModulePage(onBack: () -> Unit) {
    val s = LocalSkin.current
    SkinPage(ModelRunner.NAME, onBack) {
        Text("部分插件需在本机运行或训练模型。该组件需单独下载，可按需安装。", Modifier.padding(top = 4.dp), style = Type.body)
        Spacer(Modifier.height(14.dp))
        SkinCard { app.fds.LocalPluginCard(OptionalPackage.MODEL) }
        Text("安装后返回并重新点击「运行」。该组件会显示在系统应用列表中，不使用时可直接卸载。", Modifier.padding(top = 10.dp), style = Type.small, color = Color(s.muted))
    }
}

private fun asks(m: PluginManifest): List<Pair<String, String>> = m.permissions.sorted().map { it.label to it.note } +
    (if (m.sites.isEmpty()) emptyList() else listOf("联网" to "仅可访问：" + m.sites.sorted().joinToString("、"))) .ifEmpty { if (m.permissions.isEmpty()) listOf("不需要权限" to "仅可显示文字和向您提问") else emptyList() }

@Composable
private fun Asks(m: PluginManifest) {
    val s = LocalSkin.current
    SkinSection("申请的权限") {
        SkinCard { asks(m).forEachIndexed { n, (name, note) -> if (n > 0) SkinLine(); Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) { Text(name, style = Type.bodyStrong); Text(note, style = Type.small, color = Color(s.muted)) } } }
        if (m.canLeak) Text("注意：该插件可读取您的内容并联网，存在内容外传的可能。", Modifier.padding(top = 10.dp), style = Type.bodyStrong, color = Color(s.blocked))
    }
}

/** 一个插件，分三页：「使用」看输出，「代码」，「设置」（别人写的是「介绍」，只能看）。「运行」一直在底部。 */
@Composable
internal fun PluginPage(id: String, onGuide: () -> Unit, runNow: Boolean = false, onClose: () -> Unit) {
    val c = LocalContext.current; val version by Plugins.changes.collectAsState()
    val p = remember(version, id) { Plugins.get(c, id) } ?: run { LaunchedEffect(id) { onClose() }; return }
    val app = c.applicationContext as FdsApp; val s = LocalSkin.current
    var edit by remember(id) { mutableStateOf(TextFieldValue(Plugins.code(c, id))) }
    var tab by remember(id) { mutableStateOf(if (p.mine && edit.text.isBlank()) "code" else "use") }
    var saved by remember(id) { mutableStateOf(edit.text) }
    var note by remember(id) { mutableStateOf("") }
    val now by rememberUpdatedState(edit.text)
    var leaving by remember(id) { mutableStateOf(false) }
    /** 存上了（或本来就没改）返回 true。 */
    fun save(): Boolean { if (p.mine && now != saved) try { Plugins.saveCode(c, id, now); saved = now; note = "" } catch (e: Exception) { note = e.message ?: "未保存"; return false }; return true }
    LaunchedEffect(edit.text) { delay(700); save() }
    DisposableEffect(id) { onDispose { save() } }
    val out = remember(id) { PluginConsole.of(id) }; val running = out.running; val mine = running || out.result != null
    val back = { if (save()) onClose() else leaving = true }
    // 要运行模型、手机上还没有那个模块：先带用户去下载，不让他运行到一半才报错
    var fetch by remember(id) { mutableStateOf(false) }
    var level by remember(id) { mutableStateOf(false) }
    var auto by remember(id) { mutableStateOf(false) }
    var direct by remember(version, id) { mutableStateOf(LiveShare.on(c, id)) }
    var ai by remember(version, id) { mutableStateOf(PluginAllow.on(c, id)) }
    val lacking = { PluginPermission.MODEL in p.manifest.permissions && !OptionalPackage.MODEL.ready(c) }
    var turn by remember(id) { mutableStateOf(0) }       // 第几次点运行
    fun go() {
        if (lacking()) { fetch = true; return }
        if (!save()) return   // 没存上就不运行：手机上留着的还是旧代码
        note = ""; tab = "use"; turn++
        PluginFloat.run(c, p, now)?.let { note = it }
    }
    LaunchedEffect(id) { if (runNow) go() }
    // 有了新输出就跟着往下滚，不用自己去找；自己往上翻了就停在那里。其他两页从头看
    val scroll = rememberScrollState()
    LaunchedEffect(tab, mine, turn) {
        if (tab != "use") { scroll.scrollTo(0); return@LaunchedEffect }
        var end = -1
        if (mine) snapshotFlow { scroll.maxValue }.collect { max ->
            if (max == Int.MAX_VALUE) return@collect
            if (out.lines.isEmpty()) { end = -1; return@collect }
            if (end < 0 || scroll.value >= end - 60) scroll.scrollTo(max)
            end = max
        }
    }
    val fault = if (mine) out.result?.takeIf { !it.ok && it != PluginSession.STOPPED } else null
    SkinPage(p.manifest.title, back, scroll = scroll, action = if (tab == "code" && p.mine) ({ SkinText("文档") { onGuide() } }) else null, top = {
        SkinTabs(if (p.mine) listOf("use" to "使用", "code" to "代码", "about" to "设置") else listOf("use" to "使用", "about" to "介绍", "code" to "代码"), tab) { tab = it }
    }, bottom = {
        val focus = LocalFocusManager.current
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (tab == "code" && p.mine) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((label, key) in CodeEdit.KEYS) Key(label) { edit = CodeEdit.insert(edit, key) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val ready = edit.text.isNotBlank()
                SkinButton(if (running) "停止" else "运行", Modifier.weight(1f), enabled = running || ready, filled = !running && !p.outside) { if (running) app.runner.plugins.stop(id) else { focus.clearFocus(); go() } }
                SkinButton("浮窗", Modifier.weight(1f), enabled = ready, filled = p.outside && !running) { focus.clearFocus(); if (!save()) Unit else if (lacking()) fetch = true else note = PluginFloatService.open(c, id).orEmpty() }
            }
        }
    }) {
        ProtectSelf()
        if (leaving) AlertDialog(onDismissRequest = { leaving = false }, title = { Text("代码未保存") },
            text = { Text("$note。现在离开，本次修改将丢失。可先全选复制代码，另行保存。") },
            confirmButton = { TextButton(onClick = { leaving = false }) { Text("继续编辑") } },
            dismissButton = { TextButton(onClick = { leaving = false; onClose() }) { Text("放弃修改", color = MaterialTheme.colorScheme.error) } })
        if (note.isNotEmpty()) Text(note, Modifier.padding(bottom = 10.dp), style = Type.bodyStrong, color = Color(s.blocked))
        when (tab) {
            "use" -> {
                val about = p.manifest.summary.ifEmpty { if (edit.text.isBlank()) "没有代码，请先在「代码」中编写。" else if (mine) "" else "在其他应用中使用请点击「浮窗」；在此测试请点击「运行」，结果显示在下方。" }
                if (about.isNotEmpty()) { Text(about, style = Type.body); Spacer(Modifier.height(14.dp)) }
                val menu by androidx.compose.runtime.produceState<PluginTools.Menu?>(null, id, saved) { value = withContext(Dispatchers.IO) { PluginTools.of(c, p) } }
                SkinCard { SkinLink("信任级别", "决定哪些步骤需要确认", remember(level, version) { CageAccess.summary(c, p.subject) }, first = true) { level = true }
                    SkinLink("自动启动", "打开指定应用时自动运行", remember(auto, version) { PluginAuto.get(c, p.id)?.let { "${it.apps.size} 个应用" } ?: "关闭" }) { auto = true }
                    SkinSwitch("允许 AI 运行", "在对话中输入「运行${p.manifest.title}」，本地智能体即可启动" + (if (menu?.tools.isNullOrEmpty()) "" else "，并可使用其提供的工具") + "。插件仍仅使用自身权限", ai) { on ->
                        if (!on) { PluginAllow.put(c, p.id, false); ai = false }
                        else SensitiveConfirm.request(SensitivePolicy.OPTIONAL, c, "允许 AI 运行「${p.manifest.title}」", "本地智能体可启动和停止该插件、使用其提供的工具，并查看本次运行的输出。插件按自身的信任级别执行，仍需确认的操作照常询问；启动它的智能体被禁止的操作，插件同样无法执行。外部 AI 不能启动。",
                            { PluginAllow.put(c, p.id, true); "" }) { ai = PluginAllow.on(c, p.id); note = it } }
                    if (PluginPermission.SCREEN in p.manifest.permissions) SkinSwitch("直接读取屏幕", if (direct && !LiveShare.ready()) "高级权限未运行，系统仍会询问。请在「设置 → 工具与扩展 → 高级权限」中启动" else "开始读取屏幕时，系统不再弹出「共享屏幕」", direct) { on ->
                        if (!on) { LiveShare.put(c, p.id, false); direct = false }
                        else SensitiveConfirm.request(SensitivePolicy.OPTIONAL, c, "允许「${p.manifest.title}」直接读取屏幕", "该插件运行后可直接读取整个屏幕，无法仅共享单个应用。FDS 仅向其提供您允许的应用画面，读取期间通知栏持续显示。需要高级权限。",
                            { LiveShare.put(c, p.id, true); "" }) { direct = LiveShare.on(c, p.id); note = it } } }
                menu?.let { m ->
                    if (m.tools.isNotEmpty()) SkinSection("提供给 AI 的工具", if (ai) "在对话中直接说明需求，智能体将自动选用。" else "开启「允许 AI 运行」后，智能体方可使用。") { SkinCard { m.tools.forEachIndexed { n, t -> if (n > 0) SkinLine()
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) { Text(t.name, style = Type.bodyStrong); Text(t.about, Modifier.padding(top = 2.dp), style = Type.small, color = Color(s.muted)) } } } }
                    else if (m.error.isNotEmpty()) { Spacer(Modifier.height(12.dp)); Text("无法读取提供给 AI 的工具：${m.error}", style = Type.small, color = Color(s.blocked)) }
                }
                if (mine) Output(out, if (fault != null && fault.line > 0) ({ tab = "code" }) else null, { fetch = true }) { tab = "about" }
            }
            "code" -> {
                // 哪里错了，写在代码上面，对着改
                if (fault != null) { SkinCard {
                    Text((if (fault.line > 0) "第 ${fault.line} 行：" else "") + fault.message, Modifier.padding(horizontal = 16.dp, vertical = 12.dp), style = Type.bodyStrong, color = Color(s.blocked))
                    if (p.mine && "中文符号" in fault.message) { SkinLine(); SkinText("将中文符号全部替换为英文符号") { edit = TextFieldValue(PluginErrors.fixWide(edit.text)) } }
                    if (p.mine && "未申请" in fault.message) { SkinLine(); SkinText("前往设置开启") { tab = "about" } }
                }; Spacer(Modifier.height(12.dp)) }
                if (p.mine) Editor(edit, fault?.line ?: 0) { edit = CodeEdit.typed(edit, it) } else CodeView(edit.text)
            }
            else -> About(p, ::save, back) { fetch = true }
        }
    }
    if (fetch) ModelModulePage { fetch = false }
    if (auto) AutoPage(p) { auto = false }
    if (level) PrincipalPage(Principals.Principal(p.subject, p.manifest.title, false)) { level = false }
}

/** 自动启动：选应用。只有用户能改，安装包里带不进来。 */
@Composable
internal fun AutoPage(p: Plugins.Plugin, onBack: () -> Unit) {
    val c = LocalContext.current; val s = LocalSkin.current; var rule by remember { mutableStateOf(PluginAuto.get(c, p.id) ?: PluginAuto.Rule(emptySet())) }
    fun put(r: PluginAuto.Rule) { rule = r; PluginAuto.put(c, p.id, r) }
    SkinPage("自动启动", onBack) {
        ProtectSelf()
        Text("打开以下应用时，「${p.manifest.title}」将自动运行，并在屏幕边缘显示圆钮。权限不变，仍需确认的操作照常询问。", Modifier.padding(top = 4.dp, bottom = 14.dp), style = Type.body)
        val apps = rule.apps.map { it to app.fds.CageRuntime.appName(c, it) }.sortedBy { it.second }
        if (apps.isNotEmpty()) { SkinCard {
            apps.forEachIndexed { n, (pkg, name) -> app.fds.SkinItem(name, "应用", "移除", n == 0) { put(rule.copy(apps = rule.apps - pkg)) } }
            SkinSwitch("离开时停止", "切换至其他应用时停止", rule.leave) { put(rule.copy(leave = it)) }
        }; Spacer(Modifier.height(12.dp)) }
        if (rule.apps.size < 20) app.fds.AppPicker("添加应用（输入名称搜索）") { if (it != c.packageName) put(rule.copy(apps = rule.apps + it)) }
        val lack = remember(rule) { listOfNotNull(if (app.fds.tools.screen.FdsAccessibilityService.instance == null) "无障碍服务" else null, if (!android.provider.Settings.canDrawOverlays(c)) "「显示在其他应用上层」" else null) }
        if (lack.isNotEmpty()) Text("还需开启" + lack.joinToString("和") + "，否则无法识别当前应用。", Modifier.padding(top = 12.dp), style = Type.bodyStrong, color = Color(s.blocked))
        Text("手动停止后，需离开并重新打开该应用才会再次运行。智能体执行任务期间不会运行。", Modifier.padding(top = 12.dp), style = Type.small, color = Color(s.muted))
    }
}

@Composable
private fun Key(label: String, onClick: () -> Unit) {
    val s = LocalSkin.current
    Text(label, Modifier.clip(Round.button).background(Color(s.selected)).clickable(role = Role.Button, onClick = onClick).heightIn(min = 44.dp).widthIn(min = 44.dp).wrapContentHeight().padding(horizontal = 12.dp),
        style = MONO, color = Color(s.mutedOnSelected), textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1)
}

/** 行号和代码用同一种字和行高，对得齐。bad：出错的那一行。 */
@Composable
private fun Numbers(count: Int, bad: Int) {
    val s = LocalSkin.current
    Text(androidx.compose.ui.text.buildAnnotatedString { for (n in 1..count) { if (n > 1) append('\n')
        if (n == bad) { pushStyle(androidx.compose.ui.text.SpanStyle(color = Color(s.bg), background = Color(s.blocked))); append(" $n "); pop() } else append(" $n ") } },
        Modifier.padding(end = 6.dp), style = MONO, color = Color(s.muted), textAlign = androidx.compose.ui.text.style.TextAlign.End, softWrap = false)
}

@Composable
private fun Editor(value: TextFieldValue, bad: Int, onChange: (TextFieldValue) -> Unit) {
    val s = LocalSkin.current; val lines = value.text.count { it == '\n' } + 1
    Row(Modifier.fillMaxWidth().clip(Round.card).background(Color(s.card)).border(1.dp, Color(s.cardEdge), Round.card).padding(vertical = 14.dp).padding(start = 8.dp)) {
        Numbers(lines, bad)
        BasicTextField(value, onChange, Modifier.weight(1f).horizontalScroll(rememberScrollState()).heightIn(min = 220.dp).padding(end = 16.dp), textStyle = MONO.copy(color = Color(s.ink)), cursorBrush = SolidColor(Color(s.primary)),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false)) { field ->
            Box { if (value.text.isEmpty()) Text("在此编写代码", style = MONO, color = Color(s.muted)); field() }
        }
    }
}

@Composable
internal fun CodeView(code: String) {
    val s = LocalSkin.current
    Row(Modifier.fillMaxWidth().padding(top = 10.dp).clip(Round.card).background(Color(s.card)).border(1.dp, Color(s.cardEdge), Round.card).padding(vertical = 14.dp).padding(start = 8.dp)) {
        Numbers(code.lines().size, 0)
        SelectionContainer(Modifier.weight(1f)) { Text(code, Modifier.horizontalScroll(rememberScrollState()).padding(end = 16.dp), style = MONO, softWrap = false) }
    }
}

@Composable
private fun Output(out: PluginConsole, toCode: (() -> Unit)?, onModule: () -> Unit, onSettings: () -> Unit) {
    val s = LocalSkin.current; val r = out.result
    SkinSection("输出", if (out.running) "正在运行" else if (r == null) "" else if (r.ok) "运行完成" else if (r == PluginSession.STOPPED) "已停止" else "发生错误") {
        SkinCard { SelectionContainer { Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (out.dropped > 0) Text("前 ${out.dropped} 行未显示", style = Type.small, color = Color(s.muted))
            for (l in out.lines) Text(l, style = MONO)
            if (out.lines.isEmpty() && r?.ok != false) Text(if (out.running) "暂无输出" else "没有输出。可使用 print 显示文字", style = Type.small, color = Color(s.muted))
            if (r != null && !r.ok && r != PluginSession.STOPPED) Text((if (r.line > 0) "第 ${r.line} 行：" else "") + r.message, style = Type.bodyStrong, color = Color(s.blocked))
        } }
            if (toCode != null && r != null) { SkinLine(); SkinText("查看代码第 ${r.line} 行") { toCode() } }
            if (r != null && "未申请" in r.message) { SkinLine(); SkinText("前往设置开启") { onSettings() } }
            if (r != null && ModelRunner.NAME in r.message) { SkinLine(); SkinText("下载${ModelRunner.NAME}") { onModule() } }
        }
    }
}

@Composable
private fun About(p: Plugins.Plugin, save: () -> Boolean, onClose: () -> Unit, onModule: () -> Unit) {
    val c = LocalContext.current; val s = LocalSkin.current; val m = p.manifest
    var msg by remember { mutableStateOf("") }
    val put: ((PluginManifest) -> PluginManifest) -> Unit = { f -> try { Plugins.saveAbout(c, p.id, f) } catch (e: Exception) { msg = e.message ?: "未保存" } }
    /** 输入框里还没存的名称、简介和网站。 */
    var flush by remember { mutableStateOf({}) }
    /** 打包前先把代码和设置都存上：自动保存有延迟，直接打包会拿到旧的。没存上就不打包。 */
    val pack = { check(save()) { "代码未能保存，请返回「代码」页查看原因" }; msg = ""; flush(); check(msg.isEmpty()) { msg }
        val b = Plugins.share(c, p.id); val name = (Plugins.get(c, p.id)?.manifest ?: m).title.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().take(40).ifEmpty { "插件" } + ".fdsmod"; name to b }
    val keep = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) try { c.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(pack().second) }; msg = "已保存" } catch (e: Exception) { msg = "未保存：" + (e.message ?: "") }
    }
    val keepData = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) msg = try { c.contentResolver.openOutputStream(uri, "wt")!!.use { o -> Plugins.data(c, p.id).inputStream().use { it.copyTo(o) } }; "数据已导出" } catch (e: Exception) { "未导出：" + (e.message ?: "") }
    }
    if (p.mine) {
        var title by remember(p.id) { mutableStateOf(m.title) }
        var summary by remember(p.id) { mutableStateOf(m.summary) }
        var sites by remember(p.id) { mutableStateOf(m.sites.sorted().joinToString("\n")) }
        val wrong = PluginManifest.sites(sites) == null
        val commit = { val t = title.trim(); val l = PluginManifest.sites(sites)
            put { it.copy(title = t.ifEmpty { it.title }, summary = summary.replace('\n', ' ').trim(), sites = l ?: it.sites) } }
        LaunchedEffect(title, summary, sites) { delay(500); commit() }
        // 写完马上返回也要存上
        val last by rememberUpdatedState(commit)
        androidx.compose.runtime.SideEffect { flush = { check(PluginManifest.sites(sites) != null) { "网站格式不正确，请修改后再试" }; last() } }
        DisposableEffect(p.id) { onDispose { if (Plugins.get(c, p.id) != null) last() } }
        OutlinedTextField(title, { title = it.replace("\n", "").take(48) }, Modifier.fillMaxWidth(), label = { Text("名称") }, singleLine = true)
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(summary, { summary = it.take(240) }, Modifier.fillMaxWidth(), label = { Text("简介（一句话说明用途）") })
        SkinSection("所需权限", "未开启的权限插件无法使用。开启仅表示可以申请，每一步仍按信任级别确认。") {
            SkinCard { PluginPermission.values().forEachIndexed { n, x -> SkinSwitch(x.label, x.note, x in m.permissions, n == 0) { on -> put { it.copy(permissions = if (on) it.permissions + x else it.permissions - x) } } } }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(sites, { sites = it }, Modifier.fillMaxWidth(), label = { Text("可访问的网站（每行一个，不联网则留空）") }, isError = wrong,
                supportingText = if (wrong) ({ Text("格式如 example.com，最多 ${PluginManifest.MAX_SITES} 个") }) else null)
            if (m.canLeak) Text("他人安装时将提示：该插件存在内容外传的可能。", Modifier.padding(top = 8.dp), style = Type.small, color = Color(s.muted))
        }
    } else {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { Text(m.summary, Modifier.weight(1f, fill = false), style = Type.body); Pill("未经审核", s.selected, s.ink) }
        Text("第 ${m.version} 版，作者指纹 " + p.author.take(16).chunked(4).joinToString(" "), Modifier.padding(top = 6.dp), style = Type.small, color = Color(s.muted))
        Asks(m)
    }
    if (PluginPermission.MODEL in m.permissions) { Spacer(Modifier.height(12.dp)); SkinCard { ModuleLink(first = true, onOpen = onModule) } }
    SkinSection("管理") {
        SkinCard {
            SkinLink("分享", if (p.mine) "生成 .fdsmod 文件，对方导入后即可使用" else "将原安装包分享给他人", first = true) {
                msg = try { send(c, pack()); "" } catch (e: Exception) { e.message ?: "操作失败" } }
            SkinLink("保存到手机") { try { flush() } catch (e: Exception) { msg = e.message ?: "未保存"; return@SkinLink }; if (p.mine && Plugins.get(c, p.id)?.manifest?.summary.isNullOrBlank()) msg = "请先填写简介，便于他人了解用途" else keep.launch(m.title.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().ifEmpty { "插件" } + ".fdsmod") }
        }
        if (msg.isNotEmpty()) Text(msg, Modifier.padding(top = 10.dp), style = Type.small, color = Color(s.muted))
        Spacer(Modifier.height(12.dp))
        val data = Plugins.data(c, p.id)
        if (data.isFile) { SkinText("导出数据") { keepData.launch("插件数据_" + p.id.takeLast(8) + ".json") }; Spacer(Modifier.height(12.dp)) }
        SkinText("删除插件", s.blocked) {
            SensitiveConfirm.request(SensitivePolicy.OPTIONAL, c, "删除插件「${m.title}」", if (p.mine) "代码将一并删除，无法恢复。如需保留，请先「保存到手机」。" else "其权限将一并收回，保存的设置和进度也将删除。重新导入仅恢复插件本身，不恢复上述数据。如需保留，请先「导出数据」。",
                { Plugins.remove(c, p.id); "已删除" }) { if (it == "已删除") onClose() else msg = it }
        }
    }
}

private fun send(c: Context, pack: Pair<String, ByteArray>) {
    val dir = File(c.cacheDir, "share").apply { mkdirs(); listFiles()?.filter { it.name.endsWith(".fdsmod") }?.forEach { it.delete() } }
    val f = File(dir, pack.first).apply { writeBytes(pack.second) }
    val uri = androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".fileprovider", f)
    c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/octet-stream").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "分享"))
}

/** 说明书。内容在 assets/plugin-guide.md，仓库里看到的是同一份。 */
@Composable
internal fun PluginGuide(onBack: () -> Unit) {
    val c = LocalContext.current; val s = LocalSkin.current
    var parts by remember { mutableStateOf<List<GuidePart>>(emptyList()) }
    LaunchedEffect(Unit) { parts = withContext(Dispatchers.IO) { GuidePart.parse(c.assets.open("plugin-guide.md").use { it.readBytes().decodeToString() }) } }
    SkinPage("插件文档", onBack) {
        val clip = androidx.compose.ui.platform.LocalClipboardManager.current
        for (p in parts) when (p.kind) {
            GuidePart.Kind.HEAD -> Text(p.text, Modifier.padding(top = 24.dp, bottom = 4.dp), style = Type.strong)
            GuidePart.Kind.TEXT -> SelectionContainer { Text(p.text, Modifier.padding(top = 8.dp), style = Type.body) }
            GuidePart.Kind.CODE -> Column(Modifier.fillMaxWidth().padding(top = 10.dp).clip(Round.tile).background(Color(s.card)).border(1.dp, Color(s.cardEdge), Round.tile)) {
                SelectionContainer { Text(p.text, Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp), style = MONO, softWrap = false) }
                SkinLine(); SkinText("复制") { clip.setText(androidx.compose.ui.text.AnnotatedString(p.text)) }
            }
        }
    }
}

/** 说明书只用到三样：小标题、段落、代码块。 */
internal class GuidePart(val kind: Kind, val text: String) {
    enum class Kind { HEAD, TEXT, CODE }
    companion object {
        fun parse(md: String): List<GuidePart> {
            val out = ArrayList<GuidePart>(); val lines = md.replace("\r\n", "\n").split('\n'); var i = 0
            while (i < lines.size) {
                val l = lines[i]
                when {
                    l.startsWith("```") -> { val end = (i + 1 until lines.size).firstOrNull { lines[it].startsWith("```") } ?: lines.size; out.add(GuidePart(Kind.CODE, lines.subList(i + 1, end).joinToString("\n"))); i = end }
                    l.startsWith("## ") -> out.add(GuidePart(Kind.HEAD, l.drop(3)))
                    l.isBlank() || l.startsWith("# ") -> {}
                    else -> out.add(GuidePart(Kind.TEXT, l.removePrefix("- ").let { if (l.startsWith("- ")) "• $it" else it }.replace("**", "").replace("`", "")))
                }
                i++
            }
            return out
        }
    }
}
