package app.fds.modules

import app.fds.TypedDialog
import android.app.Activity
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import app.fds.OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.io.File

/** 手机制作资料模块向导的纯逻辑（可单测）。签名、清单字节都由内核 ModuleMaker 生成。 */
object MakerLogic {
    const val MAX_SOURCES = 64
    const val MAX_SOURCE_CHARS = 300_000 // 约 1 MB 以内（中文 3 字节），最终以内核按字节校验为准

    fun role(r: ModuleMaker.Role) = when (r) {
        ModuleMaker.Role.REFERENCE -> "资料"
        ModuleMaker.Role.EXAMPLE -> "范例"
        ModuleMaker.Role.PROMPT -> "风格要求"
    }
    /** 返回错误提示（人话）；空表示可以提交。 */
    fun problems(title: String, summary: String, sources: List<ModuleMaker.Source>): List<String> {
        val out = ArrayList<String>()
        if (title.isBlank()) out += "请填名字"
        if (title.trim().length > 48) out += "名字最多 48 字"
        if (summary.isBlank()) out += "请写一句话简介"
        if (summary.trim().length > 240) out += "简介最多 240 字"
        if (sources.isEmpty()) out += "至少放一份资料、范例或风格要求"
        if (sources.size > MAX_SOURCES) out += "最多 $MAX_SOURCES 份"
        sources.forEachIndexed { i, s ->
            if (s.text.isBlank()) out += "第 ${i + 1} 份是空的"
            if (s.text.length > MAX_SOURCE_CHARS) out += "第 ${i + 1} 份太长，请拆开"
        }
        return out
    }
    fun draft(title: String, summary: String, sources: List<ModuleMaker.Source>) =
        ModuleMaker.Draft(title.trim(), summary.trim(), sources.map { it.copy(text = it.text.replace("\r\n", "\n")) })
    fun error(f: ModuleMaker.Reply.Failure) = when (f.error) {
        ModuleMaker.Error.OFF -> "模块功能还没启用"
        ModuleMaker.Error.INVALID -> "内容不符合要求：" + f.message
        ModuleMaker.Error.STALE -> "预览已过期，请重新生成"
        ModuleMaker.Error.CANCELLED -> "已取消"
        ModuleMaker.Error.DENIED -> "没有通过本人验证"
        ModuleMaker.Error.FAILED -> "没成功：" + f.message
    }
    /** 已有资料库/范例的智能体（只列名字，内容等用户勾选才读）。 */
    fun agentsWithMaterial(c: Context): List<String> {
        val a = File(c.filesDir, "knowledge").listFiles()?.filter { it.isDirectory && (it.listFiles()?.isNotEmpty() == true) }?.map { it.name } ?: emptyList()
        val b = File(c.filesDir, "examples").listFiles()?.filter { it.isFile && it.name.endsWith(".json") }?.map { it.name.removeSuffix(".json") } ?: emptyList()
        return (a + b).distinct().sorted()
    }
    fun examplesText(list: List<app.fds.Examples.Ex>) = list.joinToString("\n\n---\n\n") { "问：" + it.q.trim() + "\n答：" + it.a.trim() }
}

/** 制作资料模块向导：填写 → 预览（内核冻结） → 本人确认签名。安装/导出在模块列表里另行确认。 */
@Composable
fun ModuleMakerWizard(onClose: () -> Unit, maker: ModuleMaker = ModuleMaker.current) {
    val ctx = LocalContext.current
    var title by remember { mutableStateOf("") }
    var summary by remember { mutableStateOf("") }
    val sources = remember { mutableStateListOf<ModuleMaker.Source>() }
    var preview by remember { mutableStateOf<ModuleMaker.Preview?>(null) }
    var signed by remember { mutableStateOf<ModuleMaker.Signed?>(null) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var toolTemplate by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf<ModuleMaker.Role?>(null) }
    var picking by remember { mutableStateOf(false) }
    fun close() { preview?.let { maker.discard(it.previewToken) }; onClose() }

    AlertDialog(properties = TypedDialog, onDismissRequest = { if (!busy) close() }, title = { Text("制作扩展") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!maker.ready) {
                Text("未启用。安全校验做好后，这里可以把你的资料、范例、风格要求做成模块，自己用或分享给别人。")
                return@Column
            }
            val s = signed; val p = preview
            when {
                s != null -> {
                    Text("已签名。去模块列表里可以装到本机或导出分享（会再确认一次）。")
                    Text("模块 ID：" + s.ref.id + " · 版本 " + s.ref.versionCode, style = MaterialTheme.typography.bodySmall)
                    Text("你的公钥指纹（分享时让对方核对）：", style = MaterialTheme.typography.bodySmall)
                    SelectionContainer { Text(TrustView.fingerprint(s.fingerprintHex), fontFamily = FontFamily.Monospace) }
                }
                p != null -> {
                    Text("预览（内容已冻结，签名的就是这些）", style = MaterialTheme.typography.titleSmall)
                    Text(p.title + "\n" + p.summary, style = MaterialTheme.typography.bodySmall)
                    for (f in p.files) Text(MakerLogic.role(f.role) + " · " + f.path + " · " + ModuleView.size(f.bytes), style = MaterialTheme.typography.bodySmall)
                    Text("合计 " + ModuleView.size(p.totalBytes) + " · ID " + p.ref.id, style = MaterialTheme.typography.bodySmall)
                    Text("分享前确认里面没有隐私和别人的版权内容。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                else -> {
                    OutlinedTextField(title, { title = it.take(48) }, label = { Text("名字") }, singleLine = true)
                    OutlinedTextField(summary, { summary = it.take(240) }, label = { Text("一句话简介") })
                    sources.forEachIndexed { i, src ->
                        Row {
                            Text(MakerLogic.role(src.role) + "：" + src.text.take(30).replace("\n", " ") + (if (src.text.length > 30) "…" else ""),
                                style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = { sources.removeAt(i) }) { Text("删") }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (r in ModuleMaker.Role.values()) OutlinedButton(onClick = { toolTemplate = false; adding = r }) { Text("+" + MakerLogic.role(r)) }
                    }
                    TextButton(onClick = { toolTemplate = true; adding = ModuleMaker.Role.REFERENCE }) { Text("从批处理模板创建工具") }
                    TextButton(onClick = { picking = true }) { Text("从智能体的资料库/范例里挑") }
                    val pr = MakerLogic.problems(title, summary, sources)
                    if (pr.isNotEmpty() && (title.isNotEmpty() || sources.isNotEmpty()))
                        Text(pr.joinToString("；"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
            if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        } },
        confirmButton = {
            val p = preview
            when {
                !maker.ready || signed != null -> TextButton(onClick = { close() }) { Text("完成") }
                p == null -> TextButton(enabled = !busy && MakerLogic.problems(title, summary, sources).isEmpty(), onClick = {
                    busy = true; msg = ""
                    maker.prepareContent(MakerLogic.draft(title, summary, sources.toList())) { r ->
                        busy = false
                        when (r) { is ModuleMaker.Reply.Ok -> preview = r.value; is ModuleMaker.Reply.Failure -> msg = MakerLogic.error(r) }
                    }
                }) { Text("生成预览") }
                else -> TextButton(enabled = !busy, onClick = {
                    val act = ctx as? Activity ?: run { msg = "请在 FDS 界面里操作"; return@TextButton }
                    busy = true; msg = ""
                    maker.signContent(act, p.previewToken) { r ->
                        busy = false; preview = null // 预览已被消耗
                        when (r) { is ModuleMaker.Reply.Ok -> signed = r.value; is ModuleMaker.Reply.Failure -> msg = MakerLogic.error(r) }
                    }
                }) { Text("验证并签名") }
            }
        },
        dismissButton = {
            if (preview != null && signed == null) TextButton(enabled = !busy, onClick = { preview?.let { maker.discard(it.previewToken) }; preview = null }) { Text("返回修改") }
            else if (signed == null) TextButton(enabled = !busy, onClick = { close() }) { Text("取消") }
        })

    adding?.let { r ->
        var text by remember(r) { mutableStateOf(if (toolTemplate) LineTool.SAMPLE else "") }
        AlertDialog(properties = TypedDialog, onDismissRequest = { adding = null }, title = { Text(if (toolTemplate) "编辑工具 · 每行一步" else "添加" + MakerLogic.role(r)) },
            text = { OutlinedTextField(text, { text = it }, minLines = 6, label = { Text(when (r) {
                ModuleMaker.Role.REFERENCE -> if (toolTemplate) "去空格、去空行、去重、排序" else "事实、知识、设定"
                ModuleMaker.Role.EXAMPLE -> "问题 + 理想的回答"
                ModuleMaker.Role.PROMPT -> "风格和要求，短而具体"
            }) }) },
            confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { sources.add(ModuleMaker.Source(r, text)); adding = null }) { Text("加上") } },
            dismissButton = { TextButton(onClick = { adding = null }) { Text("取消") } })
    }
    if (picking) {
        val agents = remember { MakerLogic.agentsWithMaterial(ctx) }
        AlertDialog(onDismissRequest = { picking = false }, title = { Text("从哪个智能体挑") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                if (agents.isEmpty()) Text("还没有智能体存过资料或范例。")
                for (a in agents) {
                    val files = remember(a) { app.fds.Knowledge.files(ctx, a) }
                    val exs = remember(a) { app.fds.Examples.all(ctx, a) }
                    Text(a, style = MaterialTheme.typography.titleSmall)
                    for (f in files) TextButton(onClick = {
                        val t = try { f.readText().take(MakerLogic.MAX_SOURCE_CHARS) } catch (e: Exception) { "" }
                        if (t.isNotBlank()) { sources.add(ModuleMaker.Source(ModuleMaker.Role.REFERENCE, t)); msg = "已加入：" + f.name }
                    }) { Text("资料：" + f.name) }
                    if (exs.isNotEmpty()) TextButton(onClick = {
                        sources.add(ModuleMaker.Source(ModuleMaker.Role.EXAMPLE, MakerLogic.examplesText(exs))); msg = "已加入 " + exs.size + " 条范例"
                    }) { Text("全部范例（" + exs.size + " 条）") }
                }
            } },
            confirmButton = { TextButton(onClick = { picking = false }) { Text("好了") } })
    }
}
