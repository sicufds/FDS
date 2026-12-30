package app.fds

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Create
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.List
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Star
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Scaffold
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import app.fds.core.ai.Providers
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.fds.tools.screen.FdsAccessibilityService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** “设置”页（从 MainActivity 的 HomeScreen 拆出来）。打开别的页面、清空记忆、悬浮球和语音这些还是主界面来做。 */
@Composable
internal fun SettingsPage(
    a11yOn: Boolean, overlayGranted: Boolean, refreshTick: Int, ballOn: Boolean, voiceOn: Boolean,
    memoryCount: () -> Int, onOpen: (String) -> Unit, onClearMemory: () -> Unit,
    onCompanion: (Boolean) -> Unit, onBall: (Boolean) -> Unit, onVoice: (Boolean) -> Unit,
    allMode: Boolean = false, place: androidx.compose.runtime.MutableState<String> = remember { mutableStateOf("") }, onBack: () -> Unit = {}, onRun: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var showBench by remember { mutableStateOf(false) }
    var showPrivacy by remember { mutableStateOf(false) }
    // 右上角齿轮：展开全部设置；平时只显示常用四项
    // 齿轮打开的是一个独立页面（主界面的另一页），不是原地换内容
    val showAll = allMode
    // 设置里的子页：ai / files / tools / memory / look / help；空 = 设置首页
    var sub by place
    val subTitle = mapOf("ai" to "AI 模型", "files" to "文件与备份", "tools" to "工具与扩展",
        "memory" to "记忆与隐私", "look" to "外观与通用", "help" to "帮助与关于")[sub]
    // 从「我的」直接进来的子页，返回时回「我的」，不多停一层
    var direct by remember(allMode) { mutableStateOf(false) }
    fun back() { if (sub.isNotEmpty() && !direct) sub = "" else onBack() }
    androidx.activity.compose.BackHandler(enabled = showAll) { back() }
    if (showAll) SkinHead(subTitle ?: "设置", { back() })
    else SkinHead("我的") { IconTap(Glyph.gear, "设置", Modifier.offset(x = 10.dp)) { onOpen("allsettings") } }
    // 需要你处理的事排最前：结果不明的文件操作、没开的关键权限（都没有就不显示）
    UnresolvedFileOpsSection()
    var search by remember { mutableStateOf("") }
    val term = search.trim()
    fun matches(words: String) = words.contains(term, ignoreCase = true)
    if (sub.isEmpty()) SkinSearch(search, "搜索设置，例如插件、权限、更新") { search = it }
    val sections = mutableListOf<Triple<String, List<Entry>, String>>()
    fun collectSection(title: String, entries: List<Entry>, hint: String = "") {
        val hits = entries.filter { matches(title + " " + it.title + " " + it.status) }
        if (hits.isNotEmpty()) sections.add(Triple(title, hits, hint))
    }
    val permissions = matches("系统状态 权限 悬浮窗 无障碍 读屏 后台运行")
    if (false && term.isEmpty() && permissions && (!a11yOn || !overlayGranted)) {
        Text("按需开启手机功能", style = MaterialTheme.typography.titleSmall)
        if (!a11yOn) TextButton(onClick = { app.fds.tools.screen.A11yHealth.openSettings(context) }) {
            Text("读屏与点击 · 设置无障碍服务")
        }
        if (!overlayGranted) TextButton(onClick = {
            context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName)))
        }) { Text("悬浮球与确认框 · 设置悬浮窗") }
    }
    val I = androidx.compose.material.icons.Icons.Outlined
    var askClear by remember { mutableStateOf(false) }
    val memCount = remember(askClear) { memoryCount() }
    // 1.9.81：最重要的设置放最上面——AI 动你东西时怎么兜底
    var showUndo by remember { mutableStateOf(false) }
    var showSched by remember { mutableStateOf(false) }
    // 1.9.92：换 AI、换钥匙（API Key）是最常找的设置，以前只能点工作台顶上的小字进去，没人找得到
    var showWallet by remember { mutableStateOf(false) }
    // 1.9.110：fds.open 直达钱包 / 撤回
    val navSub = FdsNav.sub.value
    androidx.compose.runtime.LaunchedEffect(navSub) {
        when (navSub) {
            "wallet" -> { showWallet = true; FdsNav.sub.value = null }
            "undo" -> { showUndo = true; FdsNav.sub.value = null }
            "wf" -> { showSched = true; FdsNav.sub.value = null }
            "look" -> if (showAll) { sub = "look"; direct = true; FdsNav.sub.value = null }
        }
    }
    // 1.9.156：AI 做出来的文件放到显眼的地方（以前藏在工具箱里，找不到）
    var showFiles by remember { mutableStateOf(false) }
    var showEdit by remember { mutableStateOf(false) }
    var showOpt by remember { mutableStateOf(false) }
    var showMods by remember { mutableStateOf(false) }
    var showDevices by remember { mutableStateOf(false) }
    var showStorage by remember { mutableStateOf(false) }
    var showBin by remember { mutableStateOf(false) }
    if (showBin) RecyclePage { showBin = false }
    // 定时任务和工作流在同一页：到点做的、一键做的、上一次做得怎样
    if (showSched) SkinPage("定时任务", { showSched = false }) { Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        WorkflowRunHost(); SchedCard(withFlows = false); WorkflowCard(onRun = { t -> showSched = false; onRun(t) })
    } }
    collectSection("文件与数据", listOf(
        Entry(I.List, "我的文件", remember(showFiles) {
            val my = try { java.io.File(context.filesDir, "userfiles").listFiles()?.count { it.isFile } ?: 0 } catch (e: Throwable) { 0 }
            val ws = try { workspaceFiles(java.io.File(context.filesDir, "code_ws")).size } catch (e: Throwable) { 0 }
            "文件 $my 个 · 工作区 $ws 个"
        }) { showFiles = true },
        Entry(I.Edit, "直接编辑手机文件", "无需复制到工作区，保存前显示差异，可随时撤回") { showEdit = true },
        Entry(I.Refresh, "撤回改动与备份", remember(showUndo) {
            val n = try { UndoLog.load(context).count { !it.undone } } catch (e: Throwable) { 0 }
            val lim = UndoLog.LIMIT_CHOICES.firstOrNull { it.first == UndoLog.limitMb(context) }?.second ?: "自动"
            "$n 条可撤回 · 备份上限：$lim"
        }) { showUndo = true },
        Entry(I.Delete, "回收站", remember(showBin) { Recycle.list(app.fds.tools.files.FsGuard.recycleDir(context)).size.let { if (it == 0) "空" else "$it 项，可以恢复" } }) { showBin = true },
        Entry(I.Build, "存储占用与上限", "查看各部分占用、清理空间、设置上限") { showStorage = true }
    ), "AI 生成的清单、表格和代码均保存在此处")
    PopPanel(visible = showFiles, onDismiss = { showFiles = false }) { MyFilesPanel() }
    PopPanel(visible = showEdit, onDismiss = { showEdit = false }) { PhoneEditPanel() }
    if (showMods) app.fds.plugin.PluginsPage { showMods = false }
    if (showDevices) DevicesPage { showDevices = false }
    PopPanel(visible = showOpt, onDismiss = { showOpt = false }) { OptionalFeaturesPanel { id, on -> if (id == "companion") onCompanion(on) } }
    // 1.9.165：存储与数据——占了多少、在哪、上限多少，都由用户看和定
    PopPanel(visible = showStorage, onDismiss = { showStorage = false }) { StorageCard() }
    collectSection("AI 模型", listOf(
        Entry(I.Lock, "密钥管理 · API 密钥", remember(showWallet) { "共 " + KeyWallet.load(context).size + " 个密钥 · 切换、查询余额、添加" }) { showWallet = true },
        Entry(I.Star, "AI 模型与接入", remember(showWallet) { try { currentAiLabel(context, (context.applicationContext as FdsApp).core) } catch (e: Throwable) { "" } }) { onOpen("model") },
        // 公测版关闭外部连接（只是入口，执行层由安全内核封锁）
        Entry(I.Send, "外部 AI 连接", app.fds.relay.relaySummaryState(context)) { onOpen("relay") },
        Entry(I.Send, "我的设备", remember(refreshTick, showDevices) { devicesSummary(context) }) { showDevices = true },
        Entry(I.Person, "AI 团队", remember { teamLabel(context) }) { onOpen("team") },
        Entry(I.Edit, "记忆", "人设、固定规则、AI 记录的信息") { onOpen("memory") }
    ), "处理余额不足、密钥失效和更换服务商")
    PopPanel(visible = showWallet, onDismiss = { showWallet = false }) { KeyWalletPanel() }
    PopPanel(visible = showUndo, onDismiss = { showUndo = false }) { UndoPanel() }
    // 1.9.97：原来行动页「更多」里的入口，按用途归到这里
    collectSection("自动化与开发", listOf(
        Entry(I.DateRange, "定时任务", remember(showSched) { val flows = app.fds.Workflows.load(context); val own = flows.map { it.schedId }.toSet(); val n = Sched.load(context).count { it.id !in own }
            if (n + flows.size == 0) "定时执行任务；常用任务可保存为工作流" else "定时 $n 个 · 工作流 ${flows.size} 个" }) { showSched = true },
        Entry(I.Create, "我的工具", "AI 为您制作的小工具") { onOpen("webtools") },
        Entry(Glyph.copy, "专注台", "添加文件，与 AI 逐项修改") { onOpen("focus") },
        Entry(I.Share, "GitHub", remember { if (app.fds.core.ai.KeyVault(context).hasKey(app.fds.tools.dev.GitHub.SLOT)) "已连接" else "未连接" } + " · 无电脑构建应用") { onOpen("gh") },
        // 公测版关闭代码执行：不显示编程环境入口
        *(if (BuildConfig.FDS_PUBLIC_BETA) emptyArray<Entry>() else arrayOf(Entry(I.Build, "编程环境与开发模式", "代码检查、Python 扩展包，开发模式开关") { onOpen("env") }))
    ), "AI 生成的内容可长期保存和使用")
    collectSection("手机控制", listOf(
        Entry(I.Lock, "高级权限", "Shizuku / Root") { onOpen("shizuku") },
        Entry(I.Lock, "AI 权限", remember(refreshTick) {
            val p = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
            (if (Tiers.current(p) == Tiers.ALL) "完全控制" else "外部 AI 信任、档位") + " · 防误触、文件访问"
        }) { onOpen("toolbox") },
        Entry(I.Home, "内置浏览器", "桌面版网页，登录一次后智能体可在其中操作") { context.startActivity(android.content.Intent(context, app.fds.browse.BrowserActivity::class.java)) },
        Entry(I.Build, "插件与扩展", remember(showMods) { val n = app.fds.plugin.Plugins.all(context).size; if (n == 0) "编写插件，或导入他人的插件" else "$n 个插件" }) { showMods = true }
    ), "AI 在本机的操作范围")
    collectSection("隐私与安全", listOf(
        Entry(I.Lock, "隐私", "敏感词、对话使用云端或本地模型") { showPrivacy = true },
        Entry(I.Person, "账号、安全与备份", remember { if (app.fds.account.CloudAccount.loggedIn(context)) "已登录 · 锁屏、导出和恢复" else "恢复码账号 · 锁屏、导出和恢复" }) { onOpen("account") }
    ), "数据保存在本机")
    PrivacyPanel(showPrivacy) { showPrivacy = false }
    if (askClear) AlertDialog(
        onDismissRequest = { askClear = false },
        title = { Text("清空记忆？") },
        text = { Text("长期记忆全部保存在本机，更换 AI 服务商不会丢失。清空后将删除近期对话、历史记录和 AI 记录的个人信息，无法恢复。您编写的固定规则将保留。") },
        confirmButton = { TextButton(onClick = {
            onClearMemory(); askClear = false
        }) { Text("清空") } },
        dismissButton = { TextButton(onClick = { askClear = false }) { Text("取消") } }
    )
    var showCaps by remember { mutableStateOf(false) }
    var showCheck by remember { mutableStateOf(false) }
    var showSetup by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(navSub) {
        when (navSub) {
            "selfcheck" -> { showCheck = true; FdsNav.sub.value = null }
            "caps" -> { showCaps = true; FdsNav.sub.value = null }
            "setup" -> { showSetup = true; FdsNav.sub.value = null }
        }
    }
    collectSection("帮助", listOf(
        Entry(I.Info, "FDS 功能说明", "当前可用的功能和缺少的条件") { showCaps = true },
        Entry(I.Lock, "一键设置", "依次开启 FDS 所需的系统权限和后台运行设置") { showSetup = true },
        Entry(I.Build, "一键自检", "检查密钥、读屏、文件、撤回状态，并可测试 AI 能力") { showCheck = true },
        Entry(I.PlayArrow, "新手引导", "") { onOpen("onboarding") },
        Entry(I.List, "任务记录", "AI 的执行步骤和长期项目") { onOpen("log") },
        Entry(I.Info, "关于", "版本、分享、反馈") { onOpen("about") }
    ))
    PopPanel(visible = showBench, onDismiss = { showBench = false }) { BenchPanel() }
    PopPanel(visible = showCaps, onDismiss = { showCaps = false }) { CapabilityPanel { showCaps = false; onOpen(it) } }
    PopPanel(visible = showCheck, onDismiss = { showCheck = false }) { SelfCheckPanel() }
    PopPanel(visible = showSetup, onDismiss = { showSetup = false }) { KeepSetupPanel { showSetup = false } }
    var expanded by remember { mutableStateOf("") }
    if (term.isNotEmpty()) {
        for ((title, items) in sections) EntryGroup(title, items)
    } else {
        val favorites = listOf("AI 模型与接入", "AI 权限", "插件与扩展", "我的文件")
        val all = sections.flatMap { it.second }
        // 齿轮 = 独立的「设置」页：全部分组平铺；平时只显示常用四项
        if (!showAll) {
            // 「我的」：日常用的。AI 模型整组放这里；权限类只在设置里
            fun pick(vararg n: String) = n.mapNotNull { name -> all.firstOrNull { it.title == name } }
            val model = all.firstOrNull { it.title == "AI 模型与接入" }; val keys = all.firstOrNull { it.title.startsWith("密钥管理") }
            val links = all.firstOrNull { it.title == "外部 AI 连接" }; val team = all.firstOrNull { it.title == "AI 团队" }
            if (model != null && keys != null && links != null && team != null) {
                val count = remember(showWallet) { KeyWallet.load(context).size }; val teamOn = remember(refreshTick) { Team.enabled(prefs) }
                Split({ m -> ModelCard(model.status.ifBlank { "未接入 AI" }, m, model.onClick) },
                    { m -> TileBox(m, "外部 AI 连接", 14.dp, Alignment.Start, links.onClick) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { if (androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenWidthDp >= 270 * it.fontScale }) GlyphIcon(Glyph.plug, LocalSkin.current.primary, 22); Text("外部 AI", style = Type.bodyStrong, maxLines = 1) }
                        Text(links.status, Modifier.padding(top = 4.dp), style = Type.small, color = Color(LocalSkin.current.muted), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) } },
                    { m -> NumTile("密钥", count.toString(), m, label = "密钥管理，API 密钥", onClick = keys.onClick) },
                    { m -> NumTile(if (teamOn) team.status else "团队", null, m, Glyph.people, teamOn, "AI 团队：" + team.status, team.onClick) })
            }
            LinkGroup("文件与扩展", pick("我的工具", "我的文件", "插件与扩展"), listOf(Glyph.tools, Glyph.folder, Glyph.app))
            val levels = remember(refreshTick) { agentLevels(context, prefs) }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { Text("常用设置", style = Type.bodyStrong); SkinCard {
                SkinLink("AI 权限", value = levels.groupingBy { it }.eachCount().toSortedMap(compareByDescending { it }).entries.let { m -> m.joinToString(" · ") { (l, n) -> if (m.size > 2) CageAccess.code(l) + " $n 个" else "$n 个 ${CageAccess.code(l)} 级" } }, icon = Glyph.shield, first = true) { onOpen("toolbox") }
                SkinLink("外观与通用", value = when (Look.mode) { "night" -> "深色"; "system" -> "跟随系统"; else -> "浅色" }, icon = Glyph.look) { FdsNav.sub.value = "look"; onOpen("allsettings") }
            } }
        }
        else if (sub.isEmpty()) {
            // 设置首页：只有 7 项，每项点进去是一页
            fun status(key: String) = when (key) {
                "ai" -> all.firstOrNull { it.title == "AI 模型与接入" }?.status ?: ""
                "files" -> all.firstOrNull { it.title == "撤回改动与备份" }?.status ?: ""
                "help" -> "当前版本 " + BuildConfig.VERSION_NAME
                else -> ""
            }
            val levels = remember(refreshTick) { agentLevels(context, prefs) }
            Box(Modifier.clip(Round.card).clickable(role = androidx.compose.ui.semantics.Role.Button) { onOpen("toolbox") }) { SkinBlock {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("AI 权限", style = Type.block)
                        Text("信任级别、名单、禁令、防误触", style = Type.small, color = Color(Skin.ON_BLOCK_MUTED))
                    }
                    GlyphIcon(Glyph.next, Skin.ON_BLOCK, 22)
                }
                // 各级别现在有几个智能体
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) { for ((l, n) in levels.groupingBy { it }.eachCount().toSortedMap()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LevelIcon(l, Skin.ON_BLOCK, 18); Text(CageAccess.code(l) + " $n 个", style = Type.small)
                } }
            } }
            EntryGroup("", listOf(
                Entry(Glyph.act, "AI 模型", "更换 AI、密钥、外部 AI、我的设备") { sub = "ai" },
                Entry(Glyph.folder, "文件与备份", status("files").ifBlank { "文件、撤回、存储" }) { sub = "files" },
                Entry(Glyph.plug, "工具与扩展", "定时任务、插件、GitHub、高级权限") { sub = "tools" },
                Entry(Glyph.eye, "记忆与隐私", "记忆、隐私、账号与备份") { sub = "memory" },
                Entry(Glyph.look, "外观与通用", "主题、悬浮球、任务限制") { sub = "look" },
                Entry(Glyph.info, "帮助与关于", status("help")) { sub = "help" }
            ))
        } else {
            val groups = mapOf(
                "ai" to listOf("AI 模型与接入", "密钥管理 · API 密钥", "外部 AI 连接", "我的设备", "AI 团队"),
                "files" to listOf("我的文件", "直接编辑手机文件", "撤回改动与备份", "回收站", "存储占用与上限"),
                "tools" to listOf("定时任务", "我的工具", "专注台", "插件与扩展", "GitHub", "编程环境与开发模式", "高级权限"),
                "memory" to listOf("记忆", "隐私", "账号、安全与备份"),
                "help" to listOf("一键设置", "FDS 功能说明", "新手引导", "一键自检", "任务记录", "关于")
            )
            val names = groups[sub].orEmpty()
            val items = names.mapNotNull { n -> all.firstOrNull { it.title == n } }
            if (items.isNotEmpty()) EntryGroup("", items)
        }
    }
    val look = matches("外观 主题 配色 皮肤")
    val updates = matches("版本 更新 公告 检查升级")
    val common = matches("常用 悬浮球 语音输入 长按")
    val token = matches("Hugging Face 令牌 hf_")
    val limits = matches("任务限制 步数 时间 分钟")
    val appearance = matches("外观 动画 背景 头像 省电")
    val clearMemory = matches("清空记忆")
    if (sections.isEmpty() && !listOf(permissions, look, updates, common, token, limits, appearance, clearMemory).any { it })
        Text("未找到相关设置，请使用更短的关键词。")

    if (updates && (term.isNotEmpty() || !showAll || sub == "help")) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("版本", style = Type.bodyStrong)
        SkinCard { UpdateCard(); SkinLink("更新公告", value = "各版本更新内容", icon = Glyph.records) { onOpen("notes") } }
    }
    // 「外观与通用」子页或搜索时才显示下面这些；「记忆与隐私」里只显示清空记忆
    if (term.isEmpty() && showAll && sub == "memory" && clearMemory) EntryGroup("", listOf(
        Entry(I.Delete, "清空记忆", "本机已记录 $memCount 条") { askClear = true }))
    val more = term.isNotEmpty() || (showAll && sub == "look")
    if (!more) return
    if (look) LookPicker()
    if (common) FdsCard {
        Text("常用", style = MaterialTheme.typography.titleMedium)
        // 1.9.193：陪伴移出常用设置，只在「可选功能」里开关；之后整个做成可下载模块
        SwitchRow("悬浮球（可在其他应用中唤起${PersonaStore.shown}）", ballOn) { onBall(it) }
        if (ballOn) SwitchRow("长按${PersonaStore.shown}进行语音输入", voiceOn) { onVoice(it) }
    }

    if (token) FdsCard {
        val vault = remember { app.fds.core.ai.KeyVault(context) }
        var hasHf by remember { mutableStateOf(vault.hasKey(app.fds.tools.ext.WebCallTool.HF_SLOT)) }
        var hfText by remember { mutableStateOf("") }
        TitleHint("Hugging Face 令牌（可选）", "AI 可在 Hugging Face 查找免费的开源工具（3D、去除背景、图像放大等）。令牌为可选项，填写后免费额度更高。令牌仅加密保存在本机，AI 无法查看，仅在访问 Hugging Face 时使用。")
        if (hasHf) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("已保存", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { vault.clear(app.fds.tools.ext.WebCallTool.HF_SLOT); hasHf = false }) { Text("清除") }
        } else {
            androidx.compose.material3.OutlinedTextField(value = hfText, onValueChange = { hfText = it.trim() }, label = { Text("以 hf_ 开头的令牌") }, singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
            TextButton(enabled = hfText.startsWith("hf_"), onClick = { vault.save(hfText, app.fds.tools.ext.WebCallTool.HF_SLOT); hfText = ""; hasHf = true }) { Text("保存") }
        }
    }
    if (clearMemory && term.isNotEmpty()) EntryGroup("其他", listOf(
        Entry(I.Delete, "清空记忆", "本机已记录 $memCount 条") { askClear = true }
    ))
    var maxStepsText by remember { mutableStateOf(prefs.getInt("max_steps", 0).toString()) }
    var maxMinText by remember { mutableStateOf(prefs.getInt("max_minutes", 0).toString()) }
    if (limits) FdsCard {
        TitleHint("任务限制", "默认不限制步数和时长，直至任务完成或您点击${PersonaStore.shown}停止。如需控制费用，可在此设置上限；0 表示不限制。步数越多，token 消耗越高。")
        androidx.compose.material3.OutlinedTextField(
            value = maxStepsText,
            onValueChange = { v ->
                val d = v.filter { it.isDigit() }.take(4)
                maxStepsText = d
                prefs.edit().putInt("max_steps", d.toIntOrNull() ?: 0).apply()
            },
            label = { Text("单个任务的最大步数（0 = 不限制）") },
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        androidx.compose.material3.OutlinedTextField(
            value = maxMinText,
            onValueChange = { v ->
                val d = v.filter { it.isDigit() }.take(4)
                maxMinText = d
                prefs.edit().putInt("max_minutes", d.toIntOrNull() ?: 0).apply()
            },
            label = { Text("单个任务的最长时间，单位分钟（0 = 不限制）") },
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
    }
    if (appearance) FdsCard {
    Text("外观细节", style = MaterialTheme.typography.titleMedium)
    SwitchRow("背景动态效果（关闭可省电）", Backdrop.motion.value) { Backdrop.set(context, it) }
    var avatarOn by remember { mutableStateOf(prefs.getBoolean(Avatar.KEY, true)) }
    SwitchRow("在界面中显示${PersonaStore.shown}（页面顶部的头像和问候）", avatarOn) {
    avatarOn = it
    prefs.edit().putBoolean(Avatar.KEY, it).apply()
    }


    }
    if (permissions) SectionTitle("系统状态")
    if (permissions) FdsCard {
    val a11yBroken = remember(refreshTick, a11yOn) { !a11yOn && app.fds.tools.screen.A11yHealth.state(context) == app.fds.tools.screen.A11yHealth.BROKEN }
    Text("读取屏幕（无障碍服务）：" + if (a11yOn) "已开启" else if (a11yBroken) "故障（请关闭后重新开启）" else "未开启")
    if (!a11yOn) {
    if (!a11yBroken) Text("开启后如系统提示「受限制的设置」，请依次打开 设置 → 应用 → FDS → 右上角⋮ → 允许受限制的设置。")
    TextButton(onClick = {
    app.fds.tools.screen.A11yHealth.openSettings(context)
    }) { Text(if (a11yBroken) "前往重新开启" else "前往开启") }
    }
    Text("悬浮窗权限：" + if (overlayGranted) "已授予" else "未授予")
    if (!overlayGranted) {
    TextButton(onClick = {
    context.startActivity(
        Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:" + context.packageName)
        )
    )
    }) { Text("前往授予") }
    }

    }
}

/** 名称在左、状态在右的一组入口。 */
@Composable
private fun LinkGroup(title: String, entries: List<Entry>, icons: List<androidx.compose.ui.graphics.vector.ImageVector>) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
    Text(title, style = Type.bodyStrong)
    SkinCard { entries.forEachIndexed { i, e -> SkinLink(e.title.substringBefore(" · "), value = e.status.let { if (it.length > 14) it.substringBefore(" · ") else it }, icon = icons.getOrNull(i), first = i == 0, onClick = e.onClick) } }
}

/** 手机里的智能体和外部 AI，现在各是什么级别。 */
private fun agentLevels(c: Context, prefs: android.content.SharedPreferences): List<app.fds.core.cage.CageNetworkPolicy.Level> = Characters.ids(prefs).map { CageAccess.effective(c, Principals.localId(it)) } +
    (try { app.fds.relay.ExternalPairing.current.connections().map { CageAccess.effective(c, Principals.externalId(it.id)) } } catch (e: Exception) { emptyList() })
