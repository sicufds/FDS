package app.fds

import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.fds.tools.files.Inbox
import app.fds.tools.files.SpecCards

const val ORGANIZE_GOAL = "整理收集箱：逐项看懂里面的文字、图片、文件，按内容分类，汇总成一个 Excel 表格（内容偏文字就做成文本文档），存到手机的 Documents 文件夹；告诉我存在哪、整理了几项、有哪些没看懂。原件留在收集箱，不要删除。"

/** “输入筐”页：所有要交给 AI 的材料（文件、截图、规则文档、要改的代码）都放这里，再一句话告诉 AI 要做什么。 */
@Composable
fun InboxScreen(busy: Boolean, onRun: (String) -> Unit) {
    val ctx = LocalContext.current
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) { kotlinx.coroutines.delay(3000); tick++ }
    }
    val files = remember(tick) { try { Inbox.list(ctx) } catch (e: Exception) { emptyList() } }
    val cards = remember(tick) { try { SpecCards.refresh(ctx); SpecCards.names } catch (e: Exception) { emptyList() } }
    var ask by remember { mutableStateOf("") }; var all by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        var ok = 0
        for (u in uris) {
            val name = try {
                ctx.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            } catch (e: Exception) { null } ?: "file"
            val f = try { ctx.contentResolver.openInputStream(u)?.use { Inbox.add(ctx, name, it) } } catch (e: Exception) { null }
            if (f != null) ok++
        }
        if (uris.isNotEmpty()) {
            Toast.makeText(ctx, if (ok == uris.size) "已添加 $ok 个文件" else "已添加 $ok 个，${uris.size - ok} 个无法读取", Toast.LENGTH_SHORT).show()
            tick++
        }
    }

    // 一张卡：标题 + 选文件 + 里面的东西
    FdsCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("收集箱 · ${files.size} 项", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Button(onClick = { pick.launch(arrayOf("*/*")) }) { Text("＋ 选择文件") }
        }
        if (files.isEmpty()) {
            Text("提供给 AI 的文件、截图和规则文档均存放于此。也可在其他应用中点击「分享 → 放进 FDS 收集箱」。",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        for (f in if (all) files else files.take(50)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val kb = (f.length() + 1023) / 1024
                Text(f.name.substringAfter('_').take(40) + " · " + (if (kb >= 1024) "%.1f MB".format(kb / 1024.0) else "$kb KB"),
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                TextButton(onClick = {
                    try { app.fds.tools.files.moveToRecycle(ctx, f) } catch (e: Exception) { }
                    tick++
                }) { Text("移除") }
            }
        }
        if (files.size > 50) TextButton(onClick = { all = !all }) { Text(if (all) "收起" else "显示全部 ${files.size} 项（当前为最新 50 项）") }
    }

    // 放了东西才出现“让 AI 做什么”
    if (files.isNotEmpty()) FdsCard {
        Text("选择处理方式", style = MaterialTheme.typography.titleSmall)
        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip(onClick = { onRun(ORGANIZE_GOAL) }, enabled = !busy, label = { Text("整理成表格") })
            AssistChip(onClick = { ask = "按收集箱中的规则文档修改代码文件 ______（写清要改什么），交付完整文件" }, label = { Text("按规则修改代码") })
        }
        OutlinedTextField(
            value = ask, onValueChange = { ask = it.take(2000) },
            label = { Text("自定义要求，例如：将 unit.ini 的血量改为 800") },
            modifier = Modifier.fillMaxWidth(), minLines = 2
        )
        Button(onClick = {
            onRun(ask.trim() + "\n（材料都在收集箱里：先用 inbox.list 看有哪些。）")
            ask = ""
        }, enabled = !busy && ask.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text(if (busy) "正在执行其他任务…" else "提交给 AI") }
    }

    // 规范卡：默认收起成一行；可以直接上传文档变成规范卡，不用让 AI 去存
    var showCards by remember { mutableStateOf(false) }
    var specMsg by remember { mutableStateOf("") }
    var peek by remember { mutableStateOf("") }
    val ui = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    val specPick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        specMsg = "正在读取文档…（PDF 需在本机逐页识别，可能需要一定时间）"
        showCards = true
        Thread {
            val saved = ArrayList<String>()
            val bad = ArrayList<String>(); val notes = ArrayList<String>()
            for (u in uris) {
                val nm = ProjectFileOps.nameAndSize(ctx, u).first
                val tmp = java.io.File(ctx.cacheDir, "spec_up_" + ProjectFileOps.safeName(nm))
                try {
                    ctx.contentResolver.openInputStream(u)?.use { i -> tmp.outputStream().use { i.copyTo(it) } }
                    val t = SpecCards.readUpload(tmp)
                    if (t == null) bad.add(nm) else { saved.add(SpecCards.saveUpload(ctx, nm, t.text)); if (t.note.isNotEmpty()) notes.add("「$nm」" + t.note) }
                } catch (e: Throwable) { bad.add(nm) } finally { tmp.delete() }
            }
            ui.post {
                specMsg = (if (saved.isNotEmpty()) "已保存：" + saved.joinToString("、") + "。AI 编写代码和配置前会先读取。" else "") + (if (notes.isEmpty()) "" else "内容不完整：" + notes.joinToString("；") + "。") +
                    (if (bad.isNotEmpty()) "未识别到文字：" + bad.joinToString("、") + "（图片、加密或损坏的文件）。" else "")
                tick++
            }
        }.start()
    }
    FdsCard {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { showCards = !showCards }) {
            Column(modifier = Modifier.weight(1f)) {
                Text("规范卡 · ${cards.size} 张", style = MaterialTheme.typography.titleSmall)
                Text("AI 编写代码前会先读取，避免写法错误", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(if (showCards) "收起" else "展开", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
        }
        Button(onClick = { specPick.launch(arrayOf("*/*")) }) { Text("＋ 上传规范卡") }
        if (specMsg.isNotEmpty()) Text(specMsg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        if (showCards) {
            if (cards.isEmpty()) Text("暂无规范卡。点击「上传规范卡」添加语法说明或接口文档（支持文本、Word、PDF、网页），每个文件生成一张卡。", style = MaterialTheme.typography.bodySmall)
            for (n in cards) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(n, modifier = Modifier.weight(1f))
                    TextButton(onClick = { peek = n }) { Text("查看") }
                    TextButton(onClick = {
                        try { SpecCards.file(ctx, n).delete(); SpecCards.refresh(ctx) } catch (e: Exception) { }
                        tick++
                    }) { Text("删除") }
                }
            }
        }
    }
    if (peek.isNotEmpty()) androidx.compose.material3.AlertDialog(
        onDismissRequest = { peek = "" },
        title = { Text("规范卡：$peek") },
        text = {
            val body = remember(peek) { SpecCards.text(ctx, peek).orEmpty() }
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(body.take(4000) + (if (body.length > 4000) "\n…（共 " + body.length + " 字）" else ""), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = { TextButton(onClick = { peek = "" }) { Text("关闭") } }
    )
}
