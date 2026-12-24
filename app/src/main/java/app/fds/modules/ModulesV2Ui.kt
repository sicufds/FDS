package app.fds.modules

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import app.fds.OutlinedButton
import app.fds.Button
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** 模块 v2 界面的纯逻辑（可单测）。只用内核给的可信展示数据，不读模块原始包。 */
object ModuleView {
    fun status(s: ModuleGateway.Status) = when (s) {
        ModuleGateway.Status.AVAILABLE -> "可安装"
        ModuleGateway.Status.DISABLED -> "已安装（停用）"
        ModuleGateway.Status.ENABLED -> "已启用"
        ModuleGateway.Status.BLOCKED -> "已被拦截"
        ModuleGateway.Status.REVOKED -> "签名已吊销"
        ModuleGateway.Status.BROKEN -> "已损坏"
    }
    fun kind(k: ModuleGateway.Kind) = when (k) {
        ModuleGateway.Kind.CONTENT -> "资料模块（只含资料、范例、提示词，不能动手机）"
        ModuleGateway.Kind.SCRIPT -> "脚本模块（在隔离环境里运行）"
    }
    fun action(a: ModuleGateway.Action) = when (a) {
        ModuleGateway.Action.INSTALL -> "安装"
        ModuleGateway.Action.UPDATE -> "更新"
        ModuleGateway.Action.ENABLE -> "启用"
        ModuleGateway.Action.DISABLE -> "停用"
        ModuleGateway.Action.UNINSTALL -> "卸载"
    }
    fun size(b: Long) = when {
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> "${b / 1024} KB"
        else -> String.format(java.util.Locale.ROOT, "%.1f MB", b / 1048576.0)
    }
    /** 只给内核允许的动作，且要有对应的引用，顺序固定。 */
    fun commands(revision: String, item: ModuleGateway.Item): List<ModuleGateway.Command> =
        ModuleGateway.Action.values().filter { it in item.availableActions }.mapNotNull { a ->
            val ref = if (a == ModuleGateway.Action.INSTALL || a == ModuleGateway.Action.UPDATE) item.candidate?.ref else item.installed?.ref
            ref?.let { ModuleGateway.Command(revision, it, a) }
        }
    /** 更新时新增/去掉的工具申请（让用户看清权限变化）。 */
    fun requestDiff(old: ModuleGateway.Details?, new: ModuleGateway.Details?): Pair<List<String>, List<String>> {
        fun keys(d: ModuleGateway.Details?) = d?.requests?.map { it.toolId + "（" + it.scope + "）" }?.toSet() ?: emptySet()
        val a = keys(old); val b = keys(new)
        return (b - a).sorted() to (a - b).sorted()
    }
    fun outcome(r: ModuleGateway.Result) = when (r.outcome) {
        ModuleGateway.Outcome.APPLIED -> r.message.ifBlank { "已完成" }
        ModuleGateway.Outcome.OFF -> "模块功能还没启用"
        ModuleGateway.Outcome.DENIED -> "没有通过确认，未改动"
        ModuleGateway.Outcome.STALE -> "状态已变化，已刷新，请再看一遍"
        ModuleGateway.Outcome.FAILED -> "没成功：" + r.message
    }
}

/** 扩展模块（v2）管理区。内核未就绪时只显示「未启用」。 */
@Composable
fun ModulesV2Section(gw: ModuleGateway = ModuleGateway.current) {
    val ctx = LocalContext.current
    var snap by remember(gw) { mutableStateOf(gw.snapshot()) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    DisposableEffect(gw) { val stop = gw.observe { snap = it }; onDispose { stop() } }
    if (!snap.ready) {
        Text("未启用。安全校验做好后，这里可以安装你自己或其他开发者做的模块。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    var exportRef by remember { mutableStateOf<ModuleGateway.Ref?>(null) }
    val save = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val ref = exportRef
        exportRef = null
        if (uri != null && ref != null) ModuleHost.export(ctx,ref,uri) { msg = it }
    }
    if (snap.items.isEmpty()) Text("还没有资料扩展。点「导入」选别人发来的 .fdsmod 文件。第一次装某个作者的，要先在下面添加这个作者。", style = MaterialTheme.typography.bodyMedium)
    else Text("导入后 10 分钟内点「安装」，装好再点「启用」。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    for (it in snap.items) Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val d = it.installed ?: it.candidate
            Text(d?.title ?: it.id, style = MaterialTheme.typography.titleSmall)
            Text(ModuleView.status(it.status), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            if (d != null) {
                if (d.summary.isNotBlank()) Text(d.summary, style = MaterialTheme.typography.bodySmall)
                Text(ModuleView.kind(d.kind) + " · " + d.contents.size + " 个文件", style = MaterialTheme.typography.bodySmall)
                Text("ID：" + d.ref.id, style = MaterialTheme.typography.bodySmall)
                Text("签名者：" + d.signerLabel + " · 版本 " + d.ref.versionCode + " · " + ModuleView.size(d.bytes),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (d.requests.isEmpty()) Text("不申请任何工具权限", style = MaterialTheme.typography.bodySmall)
                else Text("申请的权限：" + d.requests.joinToString("、") { r -> r.toolId + "（" + r.scope + "）" },
                    style = MaterialTheme.typography.bodySmall)
            }
            if (it.installed != null && it.candidate != null) {
                val (add, gone) = ModuleView.requestDiff(it.installed, it.candidate)
                if (add.isNotEmpty()) Text("更新后新增权限：" + add.joinToString("、"), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error)
                if (gone.isNotEmpty()) Text("更新后不再申请：" + gone.joinToString("、"), style = MaterialTheme.typography.bodySmall)
            }
            val row = it
            val export = row.candidate ?: row.installed
            if (export != null) {
                if (row.candidate != null) Text("待安装版本 " + export.ref.versionCode + " · " + export.title)
                var sharing by remember(export.ref) { mutableStateOf(false) }
                TextButton(onClick = { sharing = !sharing }) { Text(if (sharing) "收起分享" else "分享扩展") }
                if (sharing) {
                var key by remember(export.keyId) { mutableStateOf("") }
                TextButton(onClick = { key = runCatching { ModuleHost.publicKey(export.keyId) }.getOrDefault("") }) { Text("显示分享用公钥") }
                if (key.isNotEmpty()) androidx.compose.foundation.text.selection.SelectionContainer { Text(key) }
                TextButton(onClick = {
                    exportRef = export.ref
                    save.launch(export.ref.id + ModuleContainer.SUFFIX)
                }) { Text("导出 .fdsmod · v" + export.ref.versionCode) }
                }
            }
            if (row.status == ModuleGateway.Status.ENABLED && row.installed != null) {
                var body by remember(snap.revision,row.id) { mutableStateOf("") }
                var viewing by remember(snap.revision,row.id) { mutableStateOf(false) }
                TextButton(onClick = { viewing = !viewing }) { Text(if(viewing) "收起" else "打开扩展") }
                if (viewing) {
                    val names = row.installed.contents
                    var index by remember(snap.revision, row.id) { mutableIntStateOf(0) }
                    var expanded by remember { mutableStateOf(false) }
                    if (names.size > 1) Box {
                        OutlinedButton(onClick = { expanded = true }) {
                            Text("${index+1}/${names.size} · " + names[index] + " ▾")
                        }
                        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                            names.forEachIndexed { i, path ->
                                DropdownMenuItem(text = { Text(path) }, onClick = {
                                    body = ""
                                    index = i
                                    expanded = false
                                })
                            }
                        }
                    }
                    LaunchedEffect(snap.revision,row.id,index) {
                        body = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { ModuleHost.materialAt(row.installed.ref, index) }.getOrDefault("资料不可用")
                        }
                    }
                    if (body.startsWith(LineTool.HEADER + "\n") || body.startsWith(LineTool.HEADER + "\r\n")) {
                        key(snap.revision, row.id, index, body) { LineToolPanel(body) }
                    } else {
                    Text("长按复制资料")
                    var page by remember(snap.revision,row.id,index) { mutableIntStateOf(0) }
                    val pages = remember(body) { body.chunked(3000) }
                    if (page in pages.indices) {
                        androidx.compose.foundation.text.selection.SelectionContainer { Text(pages[page]) }
                        if (pages.size > 1) Row {
                            TextButton(enabled=page>0,onClick={page--}) { Text("上一页") }
                            TextButton(enabled=page<pages.lastIndex,onClick={page++}) { Text("下一页") }
                        }
                    }
                    }
                }
            }
            it.reason?.let { r -> Text(r, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (c in ModuleView.commands(snap.revision, it)) FilledTonalButton(enabled = !busy, onClick = {
                    busy = true
                    gw.request(ctx, c) { r -> busy = false; msg = ModuleView.outcome(r); snap = gw.snapshot() }
                }) { Text(ModuleView.action(c.action)) }
            }
        }
    }
    if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun LineToolPanel(source: String) {
    var input by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<String?>(null) }
    var details by remember { mutableStateOf(false) }
    Text("批处理工具 · 仅在本机处理下方输入")
    TextButton(onClick = { details = !details }) { Text(if (details) "隐藏步骤" else "查看步骤") }
    if (details) Text(source.take(2048))
    OutlinedTextField(input, {
        input = it
        result = null
    }, label = { Text("粘贴数据，每行一条") }, minLines = 3, maxLines = 6, isError = input.length > 16000)
    if (input.length > 16000) Text("最多 16000 个字符")
    Button(enabled = input.length in 1..16000, onClick = {
        result = runCatching { LineTool.run(source, input) }.getOrElse { "无法运行：" + it.message }
    }) { Text("运行") }
    result?.let { output ->
        Text("结果 · 长按复制")
        androidx.compose.foundation.text.selection.SelectionContainer { Text(output.ifEmpty { "没有匹配项" }) }
    }
}
