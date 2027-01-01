package app.fds

import androidx.compose.material3.OutlinedTextField
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.KeyboardArrowRight
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import android.content.Context
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import app.fds.core.ai.Providers
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.window.DialogProperties
import android.content.SharedPreferences
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Slider
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 统一的界面小部件：
 * - InfoIcon：标题旁边的 ⓘ，点一下弹出说明气泡（说明不再常驻占地方）
 * - PopPanel：屏幕正中间弹出的窗口（缩放 + 渐显），点外面收起
 */

/** 里面要打字的弹窗：点到外面不关，写了一半的不会丢。返回键和「取消」照常。 */
internal val TypedDialog = DialogProperties(dismissOnClickOutside = false)

/** 浮层：在屏幕正中间弹出一个窗口（缩放 + 渐显，背后变暗），点外面或返回键调用 onDismiss。 */
@Composable
fun PopPanel(
    visible: Boolean,
    onDismiss: () -> Unit,
    offsetY: Int = 0,
    maxWidth: Int = 420,
    content: @Composable ColumnScope.() -> Unit
) {
    val state = remember { MutableTransitionState(false) }
    LaunchedEffect(visible) { state.targetState = visible }
    if (!state.currentState && !state.targetState) return
    // 在输入框里点过，就当作写了东西：点外面只收起键盘，不关面板
    var typed by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val focus = androidx.compose.ui.platform.LocalFocusManager.current
        // 背后再压暗一层，弹窗和下面的页面分得清
        val scrim by androidx.compose.animation.core.animateFloatAsState(
            if (state.targetState) 0.35f else 0f, androidx.compose.animation.core.tween(220), label = "scrim"
        )
        Box(
            modifier = Modifier.fillMaxSize()
                .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = scrim))
                .clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null
            ) { if (typed) focus.clearFocus() else onDismiss() },
            contentAlignment = Alignment.Center
        ) {
            AnimatedVisibility(
                visibleState = state,
                enter = fadeIn(tween(200)) + scaleIn(tween(260), initialScale = 0.86f) +
                    androidx.compose.animation.slideInVertically(tween(260)) { it / 12 },
                exit = fadeOut(tween(140)) + scaleOut(tween(160), targetScale = 0.92f)
            ) {
                Surface(
                    shape = Round.button,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = 6.dp,
                    shadowElevation = 16.dp,
                    modifier = Modifier.padding(horizontal = 16.dp).widthIn(max = maxWidth.dp)
                        // 点窗口里面不算“点外面”
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
                ) {
                    Column {
                        // 只有几行字的小说明不用；其他面板给一个看得见的关闭
                        if (maxWidth > 300) Row(Modifier.fillMaxWidth().padding(top = 4.dp, end = 4.dp), horizontalArrangement = Arrangement.End) { IconTap(Glyph.close, "关闭", color = LocalSkin.current.muted, onClick = onDismiss) }
                        Column(
                            modifier = Modifier.onFocusChanged { if (it.hasFocus) typed = true }.padding(start = 16.dp, end = 16.dp, bottom = 16.dp, top = if (maxWidth > 300) 0.dp else 16.dp).heightIn(max = 600.dp).verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            content = content
                        )
                    }
                }
            }
        }
    }
}

/** 标题旁的 ⓘ：点一下在旁边弹出说明气泡。 */
@Composable
fun InfoIcon(text: String) {
    var show by remember { mutableStateOf(false) }
    Box {
        Icon(
            Icons.Outlined.Info,
            contentDescription = "说明",
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(44.dp).clip(CircleShape).clickable { show = !show }.padding(13.dp)
        )
        PopPanel(visible = show, onDismiss = { show = false }, offsetY = 60, maxWidth = 300) {
            Text(text, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** 标题 + ⓘ 说明。 */
@Composable
fun TitleInfo(title: String, info: String, modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.width(6.dp))
        InfoIcon(info)
    }
}

/** 浮层里的标题行。 */
@Composable
fun PanelTitle(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
}

/** 工作台用到的小部件：AI 回复的简单排版、分组入口、当前 AI 的名字。 */
object Md {
    private val inline = Regex("\\*\\*(.+?)\\*\\*|__(.+?)__|`([^`\\n]+)`|\\[([^\\]\\n]+)\\]\\((https?://[^)\\s]+)\\)")
    private val heading = Regex("^\\s{0,3}#{1,6}\\s+")
    private val bullet = Regex("^(\\s*)[-*+]\\s+")
    private val tableSep = Regex("^\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?$")

    /**
     * 把 AI 回复里常见的 Markdown 排成普通文字：**粗体**、# 标题、- 列表、> 引用、--- 分隔线。
     * 不认识的符号原样保留；落单的 ** 去掉，免得满屏星号。
     */
    fun render(src: String): AnnotatedString = buildAnnotatedString {
        var first = true
        var inCode = false
        fun newline() { if (!first) append('\n'); first = false }
        for (raw in src.replace("\r", "").lines()) {
            var line = raw
            var bold = false
            var big = false
            val t = line.trim()
            // ``` 代码块：去掉围栏，里面原样用等宽字
            if (t.startsWith("```")) { inCode = !inCode; continue }
            if (inCode) {
                newline()
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = androidx.compose.ui.graphics.Color(0x1A8888AA))) { append(raw) }
                continue
            }
            // 表格的 |---|---| 分隔行不显示
            if (t.contains('|') && tableSep.matches(t)) continue
            when {
                heading.containsMatchIn(line) -> { line = line.replaceFirst(heading, ""); bold = true; big = true }
                t == "---" || t == "***" || t == "___" -> line = "────────"
                t.startsWith(">") -> line = "▎" + t.removePrefix(">").trimStart()
                t.length > 2 && t.startsWith("|") && t.endsWith("|") -> line = t.trim('|').split('|').joinToString("  ·  ") { it.trim() }
                bullet.containsMatchIn(line) -> line = line.replaceFirst(bullet, "$1• ")
            }
            newline()
            val start = length
            var j = 0
            for (m in inline.findAll(line)) {
                append(line.substring(j, m.range.first).replace("**", ""))
                val strong = m.groups[1]?.value ?: m.groups[2]?.value
                val link = m.groups[4]?.value
                when {
                    strong != null -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(strong) }
                    link != null -> withStyle(SpanStyle(textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline)) { append(link) }
                    else -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = androidx.compose.ui.graphics.Color(0x1A8888AA))) { append(m.groups[3]?.value ?: "") }
                }
                j = m.range.last + 1
            }
            append(line.substring(j).replace("**", ""))
            if (bold) addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, length)
            if (big) addStyle(SpanStyle(fontSize = androidx.compose.ui.unit.TextUnit(1.12f, androidx.compose.ui.unit.TextUnitType.Em)), start, length)
        }
    }
}

/** AI 回复：排好版，太长先收起，点“展开全文”看完整的。 */
@Composable
fun AnswerText(text: String, collapsedLines: Int = 8) {
    val made = remember(text) { ChatBox.split(text) }
    if (made.second.isNotEmpty()) { androidx.compose.foundation.layout.Column { AnswerText(made.first, collapsedLines); ChatFiles(made.second) }; return }
    // 回复里的 ```widget 代码块画成可交互的小部件（隔离、断网），其余照常排版
    val parts = remember(text) { WidgetBlocks.split(text) }
    if (parts.size > 1 || parts.firstOrNull()?.first == true) {
        androidx.compose.foundation.layout.Column {
            for ((isWidget, body) in parts) {
                if (isWidget) InlineWidget(body) else if (body.isNotBlank()) PlainAnswer(body, collapsedLines)
            }
        }
        return
    }
    PlainAnswer(text, collapsedLines)
}

@Composable
private fun PlainAnswer(text: String, collapsedLines: Int) {
    var full by remember(text) { mutableStateOf(false) }
    val shown = remember(text) { Md.render(text.trim()) }
    val long = text.length > 280 || text.count { it == '\n' } >= collapsedLines
    Text(
        shown,
        style = MaterialTheme.typography.bodyMedium,
        maxLines = if (full || !long) Int.MAX_VALUE else collapsedLines,
        overflow = TextOverflow.Ellipsis
    )
    if (long) Text(
        if (full) "收起" else "展开全文",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.clickable { full = !full }.padding(vertical = 4.dp)
    )
}

/** 现在干活的是哪个 AI（一行字）。 */
fun currentAiLabel(ctx: Context, core: FdsCore): String {
    val p = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    return when (p.getString("ai_source", "cloud")) {
        "web" -> (p.getString("web_site", "") ?: "").let { if (it.isBlank()) "网页版（未选择网站）" else WebBrains.name(ctx, it) }
        "local" -> app.fds.local.LocalModels.selectedName(ctx)?.let { "本地 · " + it.substringBeforeLast('.') } ?: "本地模型（未导入）"
        else -> {
            val id = p.getString("provider", "deepseek") ?: "deepseek"
            val pv = Providers.byId(id)
            if (!core.keyVault.hasKey(Providers.slot(id))) "未接入 AI"
            else pv.name.substringBefore("（") + " · " + (p.getString(if (id == "deepseek") "model" else "model_$id", pv.defaultModel) ?: pv.defaultModel)
        }
    }
}

/** AI 团队现在是哪种组法。 */
fun teamLabel(ctx: Context): String {
    val p = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    return when {
        !Team.enabled(p) -> "单模型执行"
        p.getBoolean(app.fds.team.Council.PREF_ON, false) -> "AI 议会"
        else -> "已组建团队"
    }
}

/** 分组入口：一个小标题 + 一张卡片，里面一行一个入口（图标、名字、状态、›）。 */
class Entry(val icon: ImageVector, val title: String, val status: String, val onClick: () -> Unit)

@Composable
fun EntryGroup(title: String, entries: List<Entry>, hint: String = "") {
    if (entries.isEmpty()) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (title.isNotBlank()) Column {
            Text(title, style = Type.bodyStrong)
            if (hint.isNotEmpty()) Text(hint, style = Type.small, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SkinCard { entries.forEachIndexed { i, e -> SkinLink(e.title, e.status, icon = e.icon, first = i == 0, onClick = e.onClick) } }
    }
}

/** 紧凑的页面标题；说明仅在需要时显示，保留角色和操作入口。 */
@Composable
fun PageHeader(title: String, subtitle: String, mood: String? = null, action: (@Composable () -> Unit)? = null) {
    val c = LocalContext.current
    val showAv = remember { Avatar.on(c) }
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = Type.title)
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (action != null) action() else if (mood != null && showAv) {
            Spacer(Modifier.width(12.dp))
            PersonaAvatar(mood, 44.dp)
        }
    }
}

/**
 * 这次任务做出来的文件：AI 每保存一个文件就记一笔，做完后在任务卡片上直接“打开 / 分享 / 存到下载”。
 * 以前 AI 存进“我的文件”的东西，用户在手机上根本找不到。
 */
object TaskOutputs {
    /** kind：my = FDS 的“我的文件”；fs = 手机存储里的路径（相对存储根目录）。 */
    data class Target(val kind: String, val path: String)

    @Volatile var list: List<File> = emptyList()
        private set

    /** FdsCore 启动时设好，AgentLoop 里没有 Context 可用。 */
    @Volatile var ctx: Context? = null

    fun clear() { list = emptyList() }

    private fun str(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    /** 从一次成功的工具调用里认出“做出来的文件”。纯逻辑，方便测试。 */
    fun target(toolId: String, args: JsonObject, result: JsonObject?): Target? = when (toolId) {
        "files.write" -> str(args, "name")?.let { Target("my", it) }
        "fs.write" -> str(args, "path")?.let { Target("fs", it) }
        "ws.export" -> str(args, "to")?.let { to ->
            // to 可以是完整文件路径，也可以是文件夹（这时用原文件名）
            if (to.endsWith("/") || !to.substringAfterLast('/').contains('.'))
                Target("fs", to.trimEnd('/') + "/" + (str(args, "name") ?: "").substringAfterLast('/'))
            else Target("fs", to)
        }
        "fs.zip" -> str(result, "zip")?.let { Target("fs", it) }
        "image.edit" -> (str(result, "path") ?: str(args, "out"))?.let { Target("fs", it) }
        else -> null
    }

    /** 一次调用做出来的全部文件。运行器把结果包在 data 里，成批导出的在 files 里。 */
    fun targets(toolId: String, args: JsonObject, raw: JsonObject?): List<Target> {
        val result = raw?.get("data") as? JsonObject ?: raw
        val saved = (result?.get("files") as? kotlinx.serialization.json.JsonArray)?.mapNotNull { it as? JsonObject }
        if (toolId == "ws.export" && saved != null) return saved.filter { str(it, "verified") == "true" }.mapNotNull { str(it, "phone_path") }.distinct().map { Target("fs", it) }
        return listOfNotNull(target(toolId, args, result))
    }

    /** AgentLoop 每次工具成功后调用。 */
    fun onTool(toolId: String, args: JsonObject, resultJson: String) {
        val ctx = ctx ?: return
        val result = try { Json.parseToJsonElement(resultJson) as? JsonObject } catch (e: Exception) { null }
        for (t in targets(toolId, args, result)) {
            val f = try {
                when (t.kind) {
                    "my" -> File(File(ctx.applicationContext.filesDir, "userfiles"), t.path)
                    else -> app.fds.tools.files.FsScope.asUser { app.fds.tools.files.FsGuard.resolve(ctx, t.path) }   // 已经做成的，只是显示给用户看
                }
            } catch (e: Exception) { null } ?: continue
            if (!f.isFile) continue
            list = (list.filter { it.canonicalPath != f.canonicalPath } + f).takeLast(30)
        }
    }

    private fun mime(f: File): String {
        val ext = f.extension.lowercase()
        if (ext in setOf("md", "markdown", "txt", "csv", "json", "log")) return "text/plain"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    }

    private fun uri(ctx: Context, f: File) = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", f)

    /** 用手机上的应用打开。返回 null 表示打开了，否则是原因。 */
    fun open(ctx: Context, f: File): String? = try {
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri(ctx, f), mime(f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        null
    } catch (e: ActivityNotFoundException) { "未找到可打开此类文件的应用，可先「保存到下载」或「分享」" } catch (e: Exception) { "无法打开：" + (e.message ?: "") }

    fun share(ctx: Context, f: File): String? = try {
        val send = Intent(Intent.ACTION_SEND).setType(mime(f)).putExtra(Intent.EXTRA_STREAM, uri(ctx, f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, "分享 " + f.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        null
    } catch (e: Exception) { "分享失败：" + (e.message ?: "") }

    /** 复制一份到手机的“下载/FDS”文件夹，在文件管理里就能找到。 */
    fun saveToDownloads(ctx: Context, f: File): String = try {
        "已保存至 下载/FDS/" + app.fds.net.PhoneSave.put(ctx, f.name, mime(f), f)
    } catch (e: Exception) { "保存失败：" + (e.message ?: "") }
}

/** 一个文件一行：名字、大小，后面是“打开 / 分享 / 存到下载”。 */
@Composable
fun FileRow(f: File, onDelete: (() -> Unit)? = null, onMsg: (String) -> Unit) {
    val c = LocalContext.current
    var ask by remember(f) { mutableStateOf(false) }
    // 1.9.157：更紧凑：名字和大小一行，按钮一行；多了「删除」（移到回收站，先问一句）
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(f.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(sizeText(f.length()), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f))
            TextButton(onClick = { TaskOutputs.open(c, f)?.let(onMsg) }) { Text("打开") }
            TextButton(onClick = { TaskOutputs.share(c, f)?.let(onMsg) }) { Text("分享") }
            TextButton(onClick = { onMsg(TaskOutputs.saveToDownloads(c, f)) }) { Text("保存到下载") }
            if (onDelete != null) TextButton(onClick = { ask = true }) { Text("删除", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (ask) androidx.compose.material3.AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text("删除「" + f.name + "」？") },
        text = { Text("文件将移至 FDS 回收站，不会立即清除。") },
        confirmButton = { TextButton(onClick = {
            ask = false
            onMsg(recycleOwnFile(c, f))
            onDelete?.invoke()
        }) { Text("删除", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { ask = false }) { Text("取消") } }
    )
}

/** 用户在「AI 做的文件」里手动删除：只移动 FDS 自己文件夹里的文件到 files/recycle/own。 */
fun recycleOwnFile(c: Context, f: File): String = try {
    // 1.9.214（安全主管要求）：只接受用户目录（我的文件、工作区，不含开发仓库）；拒绝符号链接；不覆盖同名；检查结果
    val base = c.applicationContext.filesDir.canonicalFile
    val allowed = listOf(File(base, "userfiles"), File(base, "code_ws")).map { it.canonicalFile }
    val repos = File(base, "code_ws/repos").canonicalFile
    require(!java.nio.file.Files.isSymbolicLink(f.toPath())) { "不处理链接文件" }
    // 从文件往上到 filesDir，每一级都不能是链接（filesDir 本身可能在系统链接下，不算）
    val absBase = c.applicationContext.filesDir.absoluteFile
    var up: File? = f.absoluteFile
    while (up != null && up != absBase) { require(!java.nio.file.Files.isSymbolicLink(up.toPath())) { "路径里有链接，不处理" }; up = up.parentFile }
    val cf = f.canonicalFile
    require(allowed.any { cf.path.startsWith(it.path + "/") }) { "仅可删除「我的文件」和工作区中的内容" }
    require(!(cf == repos || cf.path.startsWith(repos.path + "/"))) { "开发仓库无法在此删除" }
    if (cf.isDirectory) require(cf.walkTopDown().none { java.nio.file.Files.isSymbolicLink(it.toPath()) }) { "文件夹里有链接，不处理" }
    val bin = File(base, "recycle/own").also { it.mkdirs() }
    var dest: File
    val tail = Recycle.mark(cf.path.removePrefix(base.path + "/")).takeIf { it.toByteArray().size <= 220 } ?: cf.name   // 名字里记着原位置；太长放不下就只记文件名
    do { dest = File(bin, System.currentTimeMillis().toString() + "_" + java.util.UUID.randomUUID().toString().take(8) + "__" + tail) } while (dest.exists())
    val ok = cf.renameTo(dest) || (cf.isFile && run { cf.copyTo(dest, overwrite = false); cf.delete() })
    check(ok && !cf.exists()) { "移动失败" }
    "已移到回收站：" + f.name
} catch (e: Exception) { "删除失败：" + (e.message ?: "") }

private fun sizeText(b: Long): String = when {
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "%.1f KB".format(b / 1024.0)
    else -> "%.1f MB".format(b / 1024.0 / 1024.0)
}

/** 任务卡片上：这次做出来的文件。 */
@Composable
fun TaskOutputsList(key: Any?) {
    val files = remember(key) { TaskOutputs.list.filter { it.isFile } }
    var msg by remember(key) { mutableStateOf("") }
    if (files.isEmpty()) return
    Text("生成的文件", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    for (f in files) FileRow(f) { msg = it }
    if (msg.isNotEmpty()) Text(msg, style = MaterialTheme.typography.bodySmall)
}

/** 工具箱 → AI 存的文件：FDS“我的文件”文件夹里的全部文件。 */
@Composable
fun MyFilesPanel() = FilesBrowser()

/** 工作区里的文件（最新的在前，最多 200 个）。跳过开发用的仓库副本和临时文件。 */
fun workspaceFiles(root: File, bySize: Boolean = false): List<File> = try {
    root.walkTopDown()
        .onEnter { d -> d == root || !(d.name == "repos" || d.name.startsWith(".") || d.name.startsWith("_") || d.name == "__pycache__") }
        .filter { it.isFile && !it.name.startsWith("_") && !it.name.startsWith(".") }
        .toList().let { l -> if (bySize) l.sortedByDescending { it.length() } else l.sortedByDescending { it.lastModified() } }.take(300)
} catch (e: Throwable) { emptyList() }

// ================= FDS 的样子：纸与月 =================
// 蓝紫单色版画的感觉：米白纸底 + 靖紫墨色，细细的圆弧和坐标线、新月、四角星，带一点纸张颗粒。
// 深色叫“夜”：深靖夜空 + 淡紫光。

/** 外观：paper 纸（浅）/ night 夜（深）/ system 跟随系统。改了马上生效。 */
object Look {
    const val KEY = "look"
    var mode by androidx.compose.runtime.mutableStateOf("paper")
    fun load(c: Context) { mode = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getString(KEY, "paper") ?: "paper" }
    fun set(c: Context, m: String) { mode = m; c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().putString(KEY, m).apply() }
}

/** 所在 Activity 的窗口；悬浮窗里没有，返回空。 */
private fun barsOf(v: android.view.View): android.view.Window? {
    var c: Context? = v.context
    while (c is android.content.ContextWrapper) { if (c is android.app.Activity) return c.window; c = c.baseContext }
    return null
}

/** 整个 FDS 用的主题：纸 / 夜，背景画上纸纹和月亮。 */
@Composable
fun FdsTheme(content: @Composable () -> Unit) {
    val dark = when (Look.mode) {
        "night" -> true
        "system" -> androidx.compose.foundation.isSystemInDarkTheme()
        else -> false
    }
    val tc = LocalContext.current
    remember { Themes.load(tc) }
    val skin = Skin.of(dark)
    // 状态栏、手势条的图标跟着深浅走：浅色底用深色图标，否则看不清时间和电量
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.SideEffect { barsOf(view)?.let { w -> androidx.core.view.WindowCompat.getInsetsController(w, view).run { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark } } }
    androidx.compose.material3.MaterialTheme(colorScheme = skinScheme(skin, dark), typography = SkinType, shapes = SkinShapes) {
        androidx.compose.runtime.CompositionLocalProvider(LocalSkin provides skin) {
            androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Box(Modifier.fillMaxSize()) {
                    ThemedBackground(dark)
                    content()
                }
            }
        }
    }
}

/** 四角星（像版画里的小闪光）。 */
private fun sparklePath(cx: Float, cy: Float, r: Float): androidx.compose.ui.graphics.Path = androidx.compose.ui.graphics.Path().apply {
    val w = r * 0.18f
    moveTo(cx, cy - r)
    quadraticTo(cx + w, cy - w, cx + r, cy)
    quadraticTo(cx + w, cy + w, cx, cy + r)
    quadraticTo(cx - w, cy + w, cx - r, cy)
    quadraticTo(cx - w, cy - w, cx, cy - r)
    close()
}

/** 新月：一个圆减去偏过去的另一个圆。 */
private fun crescentPath(cx: Float, cy: Float, r: Float): androidx.compose.ui.graphics.Path {
    val full = androidx.compose.ui.graphics.Path().apply { addOval(androidx.compose.ui.geometry.Rect(cx - r, cy - r, cx + r, cy + r)) }
    val bite = androidx.compose.ui.graphics.Path().apply { addOval(androidx.compose.ui.geometry.Rect(cx - r * 0.55f, cy - r * 1.05f, cx + r * 1.45f, cy + r * 0.95f)) }
    return androidx.compose.ui.graphics.Path().apply { op(full, bite, androidx.compose.ui.graphics.PathOperation.Difference) }
}

/** 背景会不会动（设置 → 可选功能 里开关）。 */
object Backdrop {
    const val KEY = "bg_motion"
    // 1.9.105：默认不动。整屏背景一直重画会让中低端手机发烫、变卡；想要动的自己在外观里打开
    val motion = mutableStateOf(false)
    fun load(c: Context) { motion.value = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getBoolean(KEY + "_v2", false) }
    fun set(c: Context, on: Boolean) {
        motion.value = on
        c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().putBoolean(KEY + "_v2", on).apply()
    }

    /** 纯逻辑：0~1 之间来回的慢波（周期 period 秒，错开 phase）。 */
    fun wave(t: Float, period: Float, phase: Float = 0f): Float =
        (0.5f + 0.5f * kotlin.math.sin((t / period + phase) * 2f * Math.PI.toFloat()))
}

/**
 * 背景：纸张颗粒 + 细坐标线（不动），大圆弧、新月、四角星、一枚旋转的菱形、沿弧线走的小点（慢慢动）。
 * 都很淡，不挡字。动的那层单独重画、约 30 帧，切到后台就停。
 */
@Composable
fun FdsBackdrop(dark: Boolean) {
    val ink = MaterialTheme.colorScheme.primary
    val c = LocalContext.current
    LaunchedEffect(Unit) { Backdrop.load(c) }
    val grain = remember {
        val rnd = java.util.Random(20261127)
        List(1400) { androidx.compose.ui.geometry.Offset(rnd.nextFloat(), rnd.nextFloat()) }
    }
    // 静止层：只画一次（1.9.105：点的坐标缓存起来，不再每次重画都新建 1400 个对象）
    androidx.compose.foundation.layout.Spacer(Modifier.fillMaxSize().drawWithCache {
        val w = size.width
        val h = size.height
        val pts = grain.map { androidx.compose.ui.geometry.Offset(it.x * w, it.y * h) }
        val dot = ink.copy(alpha = if (dark) 0.10f else 0.07f)
        val line = ink.copy(alpha = if (dark) 0.14f else 0.12f)
        val hair = 1.dp.toPx() * 0.7f
        onDrawBehind {
            drawPoints(pts, androidx.compose.ui.graphics.PointMode.Points, dot, strokeWidth = 1.6f)
            drawLine(line, androidx.compose.ui.geometry.Offset(0f, h * 0.34f), androidx.compose.ui.geometry.Offset(w, h * 0.34f), hair)
            drawLine(line, androidx.compose.ui.geometry.Offset(w * 0.74f, 0f), androidx.compose.ui.geometry.Offset(w * 0.74f, h), hair)
            drawLine(line, androidx.compose.ui.geometry.Offset(0f, h * 0.82f), androidx.compose.ui.geometry.Offset(w * 0.55f, h * 0.82f), hair)
        }
    })
    // 动态层：时间只在画的时候读，不会让页面重新排版
    val time = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val moving = Backdrop.motion.value
    LaunchedEffect(moving) {
        if (!moving) return@LaunchedEffect
        val start = androidx.compose.runtime.withFrameMillis { it }
        while (true) {
            // withFrameMillis 在应用看不见时会停住，不耗电
            val now = androidx.compose.runtime.withFrameMillis { it }
            time.floatValue = (now - start) / 1000f
            // 1.9.105：动也只用约 15 帧（这些线动得很慢，看不出区别），省一半以上的电和算力
            kotlinx.coroutines.delay(66)
        }
    }
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
        val t = time.floatValue
        val w = size.width
        val h = size.height
        val line = ink.copy(alpha = if (dark) 0.22f else 0.18f)
        val faint = ink.copy(alpha = if (dark) 0.13f else 0.10f)
        val hair = 1.dp.toPx() * 0.8f
        val stroke = androidx.compose.ui.graphics.drawscope.Stroke(hair)
        val wv = { p: Float, ph: Float -> Backdrop.wave(t, p, ph) }
        val tau = 2f * Math.PI.toFloat()
        fun at(cx: Float, cy: Float, r: Float, ang: Float) =
            androidx.compose.ui.geometry.Offset(cx + r * kotlin.math.cos(ang), cy + r * kotlin.math.sin(ang))
        fun polygon(cx: Float, cy: Float, r: Float, n: Int, ang: Float) = androidx.compose.ui.graphics.Path().apply {
            for (k in 0 until n) { val o = at(cx, cy, r, ang + k * tau / n); if (k == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) }
            close()
        }
        // 大圆弧：呼吸、漂动（幅度比以前大）
        val c1 = androidx.compose.ui.geometry.Offset(w * (0.74f + 0.05f * (wv(31f, 0f) - 0.5f)), h * (0.18f + 0.03f * (wv(37f, 0.3f) - 0.5f)))
        val r1 = w * (0.46f + 0.05f * (wv(23f, 0.1f) - 0.5f))
        drawCircle(line, radius = r1, center = c1, style = stroke)
        // 同心的虚线轨道：虚线慢慢转
        drawCircle(faint, radius = r1 * 0.78f, center = c1, style = androidx.compose.ui.graphics.drawscope.Stroke(hair,
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 8.dp.toPx()), t * 6f)))
        // 轨道上的两个小点：一个顺着走、一个反着走
        val a = (t / 60f) * tau
        drawCircle(ink.copy(alpha = if (dark) 0.55f else 0.42f), radius = 3.dp.toPx(), center = at(c1.x, c1.y, r1, a))
        drawCircle(ink.copy(alpha = if (dark) 0.40f else 0.30f), radius = 2.dp.toPx(), center = at(c1.x, c1.y, r1 * 0.78f, -a * 1.4f + 1f))
        // 左下的圆 + 内接三角（反向慢转）
        val c2 = androidx.compose.ui.geometry.Offset(w * (0.10f + 0.05f * (wv(29f, 0.6f) - 0.5f)), h * (0.86f + 0.02f * (wv(41f, 0.2f) - 0.5f)))
        val r2 = w * (0.30f + 0.04f * (wv(19f, 0.4f) - 0.5f))
        drawCircle(line, radius = r2, center = c2, style = stroke)
        drawPath(polygon(c2.x, c2.y, r2, 3, -(t / 70f) * tau), faint, style = stroke)
        // 右边一枚六边形 + 里面的六角星线（顺时针慢转），大小轻轻变
        val hc = androidx.compose.ui.geometry.Offset(w * 0.86f, h * 0.52f)
        val hr = w * (0.12f + 0.025f * (wv(13f, 0.5f) - 0.5f))
        val ha = (t / 100f) * tau
        drawPath(polygon(hc.x, hc.y, hr, 6, ha), line, style = stroke)
        drawPath(polygon(hc.x, hc.y, hr, 3, ha + tau / 12f), faint, style = stroke)
        drawPath(polygon(hc.x, hc.y, hr, 3, ha + tau / 12f + tau / 6f), faint, style = stroke)
        // 一枚转动的菱形，边上套一个小正方形
        val dc = androidx.compose.ui.geometry.Offset(w * 0.30f, h * 0.58f)
        val dr = w * (0.09f + 0.02f * (wv(11f, 0.8f) - 0.5f))
        val rot = (t / 45f) * 360f
        rotate(rot, dc) {
            val p = androidx.compose.ui.graphics.Path().apply {
                moveTo(dc.x, dc.y - dr); lineTo(dc.x + dr * 0.62f, dc.y); lineTo(dc.x, dc.y + dr); lineTo(dc.x - dr * 0.62f, dc.y); close()
            }
            drawPath(p, line, style = stroke)
        }
        drawPath(polygon(dc.x, dc.y, dr * 0.45f, 4, -(t / 30f) * tau), faint, style = stroke)
        // 顶上那条横线上，一小段亮线来回扫
        val sx = w * wv(16f, 0f)
        drawLine(ink.copy(alpha = if (dark) 0.45f else 0.35f), androidx.compose.ui.geometry.Offset(sx - w * 0.06f, h * 0.34f),
            androidx.compose.ui.geometry.Offset(sx + w * 0.06f, h * 0.34f), hair * 2f)
        // 新月：轻轻上下浮
        drawPath(crescentPath(w * 0.84f, h * (0.075f + 0.006f * (wv(17f, 0.2f) - 0.5f)), w * 0.13f), ink.copy(alpha = if (dark) 0.16f else 0.10f))
        // 四角星：各自错开地一闪一闪，之间连着忽隐忽现的星座线
        val stars = listOf(Triple(0.56f, 0.07f, 9f), Triple(0.92f, 0.36f, 7f), Triple(0.18f, 0.30f, 6f), Triple(0.88f, 0.70f, 8f), Triple(0.08f, 0.62f, 5f))
        for (k in 0 until stars.size - 1) {
            val (x1, y1, _) = stars[k]
            val (x2, y2, _) = stars[(k + 2) % stars.size]
            drawLine(ink.copy(alpha = (if (dark) 0.16f else 0.12f) * wv(9f + k * 2f, k * 0.21f)),
                androidx.compose.ui.geometry.Offset(w * x1, h * y1), androidx.compose.ui.geometry.Offset(w * x2, h * y2), hair)
        }
        stars.forEachIndexed { i, (x, y, r) ->
            val tw = wv(5f + i * 1.3f, i * 0.37f)
            val base = if (dark) 0.38f else 0.30f
            drawPath(sparklePath(w * x, h * y, r.dp.toPx() * (0.8f + 0.35f * tw)), ink.copy(alpha = base * (0.55f + 0.45f * tw)))
        }
    }
}

/** 标题旁边的小标记：新月 + 一颗星。 */
@Composable
fun MoonMark(size: androidx.compose.ui.unit.Dp = 26.dp) {
    val ink = MaterialTheme.colorScheme.primary
    androidx.compose.foundation.Canvas(Modifier.size(size)) {
        val s = this.size.width
        drawPath(crescentPath(s * 0.45f, s * 0.52f, s * 0.36f), ink)
        drawPath(sparklePath(s * 0.84f, s * 0.20f, s * 0.15f), ink)
    }
}

// ================= 闪退提示 =================

/** 把一次闪退整理成能直接发给开发者的文字（纯逻辑，方便测试）。 */
object CrashText {
    /** 给 AI 看的简短原因：只有错误类型和出错的代码位置，不含错误里带的文字（可能有用户的内容）。 */
    fun brief(e: Throwable): String = generateSequence(e) { it.cause }.take(3).joinToString("；原因：") { t ->
        val at = t.stackTrace.filter { it.className.startsWith("app.fds.") }.take(4).ifEmpty { t.stackTrace.take(3) }
        t.javaClass.name + at.joinToString("") { " @ " + it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber } }

    fun of(e: Throwable, version: String): String = buildString {
        append("FDS ").append(version).append(" 异常退出\n")
        var t: Throwable? = e
        var depth = 0
        while (t != null && depth < 3) {
            if (depth > 0) append("原因：")
            append(t.javaClass.name).append(": ").append(t.message ?: "").append('\n')
            t.stackTrace.take(if (depth == 0) 10 else 5).forEach { append("  at ").append(it.toString()).append('\n') }
            t = t.cause
            depth++
        }
    }.take(4000)
}

/** 工作台最上面：上次 FDS 意外退出了，可以复制详情发给开发者。 */
@Composable
fun CrashNotice() {
    val c = LocalContext.current
    val p = remember { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var text by remember { mutableStateOf(p.getString("last_crash", "") ?: "") }
    if (text.isBlank()) return
    var copied by remember { mutableStateOf(false) }
    FdsCard {
        Text("FDS 上次异常退出", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
        Text(text.lineSequence().drop(1).firstOrNull()?.take(120) ?: "", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("可复制详情发送给开发者，以便定位问题。", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = {
                val cm = c.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("FDS 异常退出", text))
                copied = true
            }) { Text(if (copied) "已复制" else "复制详情") }
            TextButton(onClick = { p.edit().remove("last_crash").apply(); text = "" }) { Text("确定") }
        }
    }
}

/**
 * 手机设置里 FDS 的无障碍开关开着、服务却停了（系统写“此服务出现故障”）时，放在工作台最上面，一步步教用户修。
 * tick 变了（回到 FDS 时）重新查一次。
 */
@Composable
fun A11yFixCard(tick: Int) {
    val c = LocalContext.current
    var broken by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    LaunchedEffect(tick) {
        // 刚开机或刚回来时系统可能还在连，等一下再看，免得误报
        kotlinx.coroutines.delay(1500)
        broken = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val h = app.fds.tools.screen.A11yHealth
            when {
                h.state(c) != h.BROKEN -> false
                h.repair(c) -> { Thread.sleep(1500); h.state(c) == h.BROKEN }
                else -> true
            }
        }
        // 界面上已经在教了，后台就不再发通知
        if (broken) c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().putLong("a11y_warn_at", System.currentTimeMillis()).apply()
    }
    if (!broken) return
    FdsCard {
        Text("读屏服务异常", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
        Text(
            "系统设置中 FDS 的无障碍开关已开启，但服务已停止（系统显示「此服务出现故障」）。通常由 FDS 异常退出或系统省电清理导致。恢复前 AI 无法读取屏幕或点击。",
            style = MaterialTheme.typography.bodySmall
        )
        Text("处理方法：点击下方按钮，关闭 FDS 的开关后重新开启，再返回 FDS，本提示将自动消失。", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            app.fds.Button(onClick = { app.fds.tools.screen.A11yHealth.openSettings(c) }) { Text("前往重新开启") }
            TextButton(onClick = { more = !more }) { Text(if (more) "收起" else "频繁出现？") }
            KeepSetupButton()
        }
        if (more) {
            Text(
                "避免系统清理 FDS：\n" +
                    "• 荣耀 / 华为：设置 → 应用和服务 → 应用启动管理 → FDS，关闭「自动管理」，并开启允许自启动、关联启动和后台活动\n" +
                    "• 小米 / OPPO / vivo：设置 → 应用 → FDS → 省电策略选择「无限制」，并允许自启动\n" +
                    "• 在最近任务中下拉锁定 FDS，避免被一键清理\n" +
                    "• 如仍未解决，请重启手机；如出现「FDS 上次异常退出」，请复制详情发送给开发者",
                style = MaterialTheme.typography.bodySmall
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    try {
                        c.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + c.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: Exception) { }
                }) { Text("FDS 应用信息") }
                TextButton(onClick = {
                    try {
                        c.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: Exception) { }
                }) { Text("电池优化") }
            }
        }
    }
}

/** 设置里的“外观”：纸 / 夜 / 跟随系统。 */
@Composable
fun LookPicker() {
    val c = LocalContext.current
    FdsCard {
        TitleInfo("外观", "支持浅色和深色主题，可跟随系统。主色和背景可自定义，并可将主题分享给他人。")
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((id, label) in listOf("paper" to "浅色", "night" to "深色", "system" to "跟随系统")) {
                TextButton(onClick = { Look.set(c, id) }) {
                    Text((if (Look.mode == id) "✓ " else "") + label,
                        color = if (Look.mode == id) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        ThemePicker()
    }
}


/** 从 AI 回复里切出 ```widget … ``` 块。返回 (是否小部件, 内容)。 */
object WidgetBlocks {
    private val RE = Regex("""```(?:widget|fds-widget)[^
]*
([\s\S]*?)```""")
    fun split(text: String): List<Pair<Boolean, String>> {
        val out = mutableListOf<Pair<Boolean, String>>()
        var last = 0
        for (m in RE.findAll(text)) {
            if (m.range.first > last) out += false to text.substring(last, m.range.first)
            out += true to m.groupValues[1].take(200_000)
            last = m.range.last + 1
        }
        if (last < text.length) out += false to text.substring(last)
        return out.ifEmpty { listOf(false to text) }
    }
}

/** 可交互小部件：只能画图、计算、响应点击；不能联网、不能读文件、没有任何通往手机的接口。 */
@android.annotation.SuppressLint("SetJavaScriptEnabled")
@Composable
fun InlineWidget(html: String) {
    var height by remember(html) { mutableStateOf(120) }
    // 按内容自动调高：量正文里最下面的元素，内容变了（切换、展开明细）也跟着变；太长就在里面滚动
    val js = "(function(){var b=document.body;if(!b)return 0;var m=0,k=b.children;for(var i=0;i<k.length;i++){var r=k[i].getBoundingClientRect();m=Math.max(m,r.bottom+window.scrollY)}" +
        "return Math.ceil(m+(parseFloat(getComputedStyle(b).marginBottom)||0)+2)})()"
    fun measure(v: android.webkit.WebView) {
        if (v.tag == "dead") return
        v.evaluateJavascript(js) { r ->
            val h = r?.toDoubleOrNull()?.toInt() ?: 0
            if (h > 40) { val c = h.coerceAtMost(1600); if (kotlin.math.abs(c - height) > 2) height = c }
        }
        v.postDelayed({ measure(v) }, 700)
    }
    androidx.compose.material3.Surface(shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
        tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        androidx.compose.foundation.layout.Column {
            androidx.compose.ui.viewinterop.AndroidView(
                factory = { ctx ->
                    android.webkit.WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.blockNetworkLoads = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.domStorageEnabled = false
                        settings.javaScriptCanOpenWindowsAutomatically = false
                        settings.setSupportMultipleWindows(false)
                        // 不让小部件跳转到其他页面
                        webViewClient = object : android.webkit.WebViewClient() {
                            override fun shouldOverrideUrlLoading(v: android.webkit.WebView, r: android.webkit.WebResourceRequest) = true
                            override fun onPageFinished(v: android.webkit.WebView, url: String?) { measure(v) }
                        }
                        val page = WidgetKit.wrap(html)
                        loadDataWithBaseURL("about:blank", page, "text/html", "utf-8", null)
                    }
                },
                onRelease = { it.tag = "dead"; it.destroy() },
                modifier = Modifier.fillMaxWidth().height(height.dp)
            )
            // 喜欢就存起来：放进「我的工具」，以后不用再问 AI
            val ctx = androidx.compose.ui.platform.LocalContext.current
            var saved by remember(html) { mutableStateOf<String?>(null) }
            androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
                androidx.compose.material3.TextButton(enabled = saved == null, onClick = { saved = saveWidget(ctx, html) }) {
                    Text(saved?.let { "已保存：$it（「工具 → 我的工具」）" } ?: "保存到我的工具", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/** 把对话里的小部件存成「我的工具」里的一个工具；名字取网页标题或第一个大标题，重名加序号。 */
fun saveWidget(ctx: android.content.Context, html: String): String? = try {
    val raw = Regex("<title[^>]*>(.*?)</title>", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)
        ?: Regex("<h[1-3][^>]*>(.*?)</h[1-3]>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html)?.groupValues?.get(1)
        ?: "小部件"
    val clean = raw.replace(Regex("<[^>]*>"), "").replace(Regex("&[a-z#0-9]+;"), "").trim()
    val base = app.fds.tools.device.WebTools.safeName(clean)
    val dir = app.fds.tools.device.WebTools.dir(ctx)
    var name = base; var n = 2
    while (java.io.File(dir, "$name.html").exists()) { name = base.take(17) + "_" + n; n++ }
    val page = WidgetKit.wrap(html)
    java.io.File(dir, "$name.html").writeText(page)
    name
} catch (e: Exception) { null }
