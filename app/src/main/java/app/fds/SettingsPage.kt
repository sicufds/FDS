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

/** 「工具」和「本机」两页，以及「外观与通用」「帮助与关于」两个子页。入口只登记一处，两页各取自己的；搜索时列出全部。打开别的页面由主界面来做。 */
@Composable
internal fun SettingsPage(
    a11yOn: Boolean, overlayGranted: Boolean, refreshTick: Int, ballOn: Boolean, voiceOn: Boolean,
    memoryCount: () -> Int, onOpen: (String) -> Unit, onClearMemory: () -> Unit,
    onBall: (Boolean) -> Unit, onVoice: (Boolean) -> Unit,
    view: String = "device", onBack: () -> Unit = {}
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var showBench by remember { mutableStateOf(false) }
    var showPrivacy by remember { mutableStateOf(false) }
    val sub = if (view == "look" || view == "help") view else ""
    when (view) { "tools" -> SkinHead("工具"); "look" -> SkinHead("外观与通用", onBack); "help" -> SkinHead("帮助与关于", onBack); else -> SkinHead("本机") }
    // 需要你处理的事排最前：结果不明的文件操作、没开的关键权限（都没有就不显示）
    if (view == "device") UnresolvedFileOpsSection()
    var search by remember { mutableStateOf("") }
    val term = search.trim()
    fun matches(words: String) = words.contains(term, ignoreCase = true)
    if (sub.isEmpty()) SkinSearch(search, "搜索功能与设置") { search = it }
    val sections = mutableListOf<Triple<String, List<Entry>, String>>()
    /** old：改版以前的名称，仍可搜到。 */
    fun collectSection(title: String, entries: List<Entry>, hint: String = "", old: String = "") {
        val hits = entries.filter { matches(title + " " + old + " " + it.title + " " + it.status) }
        if (hits.isNotEmpty()) sections.add(Triple(title, hits, hint))
    }
    val permissions = matches("系统状态 权限 悬浮窗 无障碍 读屏 后台运行")
    val I = androidx.compose.material.icons.Icons.Outlined
    var askClear by remember { mutableStateOf(false) }
    val memCount = remember(askClear) { memoryCount() }
    // 1.9.81：最重要的设置放最上面——AI 动你东西时怎么兜底
    // 1.9.92：换 AI、换钥匙（API Key）是最常找的设置，以前只能点工作台顶上的小字进去，没人找得到
    var showWallet by remember { mutableStateOf(false) }
    // 1.9.110：fds.open 直达钱包 / 撤回
    val navSub = FdsNav.sub.value
    androidx.compose.runtime.LaunchedEffect(navSub) {
        if (view == "device") when (navSub) {
            "wallet" -> { showWallet = true; FdsNav.sub.value = null }
        }
    }
    // 1.9.156：AI 做出来的文件放到显眼的地方（以前藏在工具箱里，找不到）
    var showFiles by remember { mutableStateOf(false) }
    var showEdit by remember { mutableStateOf(false) }
    var showRecipes by remember { mutableStateOf(false) }
    var showMods by remember { mutableStateOf(false) }
    var showDevices by remember { mutableStateOf(false) }
    var showBans by remember { mutableStateOf(false) }
    var showPython by remember { mutableStateOf(false) }
    var showLinux by remember { mutableStateOf(false) }
    var showStorage by remember { mutableStateOf(false) }
    collectSection("文件与数据", listOf(
        Entry(I.List, "我的文件", remember(showFiles) {
            val my = try { java.io.File(context.filesDir, "userfiles").listFiles()?.count { it.isFile } ?: 0 } catch (e: Throwable) { 0 }
            val ws = try { workspaceFiles(java.io.File(context.filesDir, "code_ws")).size } catch (e: Throwable) { 0 }
            "文件 $my 个 · 工作区 $ws 个"
        }) { showFiles = true },
        Entry(I.Edit, "直接编辑手机文件", "无需复制到工作区，保存前显示差异，可随时撤回") { showEdit = true },
        Entry(I.Build, "存储占用与上限", "查看各部分占用、清理空间、设置上限") { showStorage = true }
    ), "AI 生成的清单、表格和代码均保存在此处")
    PopPanel(visible = showFiles, onDismiss = { showFiles = false }) { MyFilesPanel() }
    PopPanel(visible = showEdit, onDismiss = { showEdit = false }) { PhoneEditPanel() }
    if (showMods) app.fds.plugin.PluginsPage { showMods = false }
    if (showDevices) DevicesPage { showDevices = false }
    PopPanel(visible = showRecipes, onDismiss = { showRecipes = false }) { RecipesPanel() }
    // 1.9.165：存储与数据——占了多少、在哪、上限多少，都由用户看和定
    PopPanel(visible = showStorage, onDismiss = { showStorage = false }) { StorageCard() }
    collectSection("智能体", listOf(
        Entry(I.Person, "对话与群聊", "与智能体对话，设置其模型、人设和权限") { onOpen("agents") },
        Entry(I.Lock, "权限管理", "各智能体的级别、能力、名单和禁令") { onOpen("toolbox") },
        // 公测版关闭外部连接（只是入口，执行层由安全内核封锁）
        Entry(I.Send, "外部 AI 连接", app.fds.relay.relaySummaryState(context)) { onOpen("relay") },
        Entry(I.Send, "我的设备", remember(refreshTick, showDevices) { devicesSummary(context) }) { showDevices = true },
        Entry(I.Person, "AI 团队", remember { teamLabel(context) }) { onOpen("team") },
        Entry(I.Edit, "记忆", "人设、固定规则、AI 记录的信息") { onOpen("memory") }
    ), old = "AI 权限 设置")
    collectSection("行动", listOf(
        Entry(I.DateRange, "定时任务", remember { schedSummary(context) }) { onOpen("wf") },
        Entry(I.List, "任务记录", "AI 的执行步骤和长期项目") { onOpen("log") },
        Entry(I.List, "实时终端", "正在执行的每一步") { onOpen("term") },
        Entry(I.List, "任务日记", "每个任务的过程和结果") { onOpen("journal") },
        Entry(I.Refresh, "撤回改动与备份", remember { val n = try { UndoLog.load(context).count { !it.undone } } catch (e: Throwable) { 0 }; "$n 条可撤回" }) { onOpen("undo") },
        Entry(I.Delete, "回收站", remember { Recycle.list(app.fds.tools.files.FsGuard.recycleDir(context)).size.let { if (it == 0) "空" else "$it 项，可以恢复" } }) { onOpen("bin") },
        Entry(I.List, "收集箱与规范卡", "提供给 AI 的文件和规范卡") { onOpen("inbox") }
    ), old = "记录 工作流")
    collectSection("AI 服务", listOf(
        Entry(I.Star, "AI 模型与接入", remember(showWallet) { try { currentAiLabel(context, (context.applicationContext as FdsApp).core) } catch (e: Throwable) { "" } }) { onOpen("model") },
        Entry(I.Lock, "密钥管理 · API 密钥", remember(showWallet) { "共 " + KeyWallet.load(context).size + " 个密钥 · 切换、查询余额、添加" }) { showWallet = true }
    ), "处理余额不足、密钥失效和更换服务商", "AI 模型 我的")
    PopPanel(visible = showWallet, onDismiss = { showWallet = false }) { KeyWalletPanel() }
    collectSection("扩展", listOf(
        Entry(Glyph.app, "插件与扩展", remember(showMods) { val n = app.fds.plugin.Plugins.all(context).size; if (n == 0) "编写插件，或导入他人的插件" else "$n 个插件" }) { showMods = true },
        Entry(Glyph.code, "Python 工作台", "在本机分析文件、处理数据") { showPython = true },
        Entry(Glyph.code, "Linux 环境", remember(showLinux) { app.fds.linux.linuxSummary(context) }) { showLinux = true },
        Entry(Glyph.globe, "内置浏览器", "桌面版网页，登录一次后智能体可在其中操作") { context.startActivity(android.content.Intent(context, app.fds.browse.BrowserActivity::class.java)) }
    ), old = "手机控制 工具与扩展 资料扩展 外部服务 MCP 本地推理")
    collectSection("制作", listOf(
        Entry(Glyph.tools, "我的工具", "AI 为您制作的小工具") { onOpen("webtools") },
        Entry(Glyph.copy, "专注台", "添加文件，与 AI 逐项修改") { onOpen("focus") },
        Entry(Glyph.calendar, "操作配方", "AI 完成手机操作后记录的步骤，可停用或删除") { showRecipes = true }
    ), old = "自动化与开发")
    collectSection("开发", listOf(
        Entry(I.Share, "GitHub", remember { if (app.fds.core.ai.KeyVault(context).hasKey(app.fds.tools.dev.GitHub.SLOT)) "已连接" else "未连接" } + " · 无电脑构建应用") { onOpen("gh") },
        // 公测版关闭代码执行：不显示编程环境入口
        *(if (BuildConfig.FDS_PUBLIC_BETA) emptyArray<Entry>() else arrayOf(Entry(I.Build, "编程环境与开发模式", "代码检查、Python 扩展包，开发模式开关") { onOpen("env") }))
    ), old = "自动化与开发")
    collectSection("安全", listOf(
        Entry(I.Lock, "系统授权", "安卓权限的状态和开启入口、防误触、敏感确认") { onOpen("system") },
        Entry(I.Lock, "高级权限", "Shizuku / Root、专用设备") { onOpen("shizuku") },
        Entry(Glyph.shield, "全局禁令", remember(showBans) { CageAccess.commonCount(context)?.let { if (it == 0) "未添加" else "$it 项，对所有智能体生效" } ?: "记录无法读取，已全部停用" }) { showBans = true },
        Entry(Glyph.eye, "隐私", "敏感词、对话使用云端或本地模型") { showPrivacy = true },
        Entry(Glyph.me, "账号、安全与备份", remember { if (app.fds.account.CloudAccount.loggedIn(context)) "已登录 · 锁屏、导出和恢复" else "恢复码账号 · 锁屏、导出和恢复" }) { onOpen("account") },
        Entry(I.Delete, "清空记忆", "本机已记录 $memCount 条") { askClear = true }
    ), old = "AI 权限 隐私与安全 手机控制 DPM")
    if (showBans) SkinPage("全局禁令", { showBans = false }) { CommonBans() }
    if (showPython) app.fds.core.pytask.PyWorkbench { showPython = false }
    if (showLinux) app.fds.linux.LinuxPage { showLinux = false }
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
        if (view == "device") when (navSub) {
            "selfcheck" -> { showCheck = true; FdsNav.sub.value = null }
            "caps" -> { showCaps = true; FdsNav.sub.value = null }
            "setup" -> { showSetup = true; FdsNav.sub.value = null }
        }
    }
    collectSection("帮助与关于", listOf(
        Entry(I.Info, "FDS 功能说明", "当前可用的功能和缺少的条件") { showCaps = true },
        Entry(I.Lock, "一键设置", "依次开启 FDS 所需的系统权限和后台运行设置") { showSetup = true },
        Entry(I.Build, "一键自检", "检查密钥、读屏、文件、撤回状态，并可测试 AI 能力") { showCheck = true },
        Entry(I.PlayArrow, "新手引导", "") { onOpen("onboarding") },
        Entry(I.Info, "关于", "版本、分享、反馈") { onOpen("about") }
    ))
    PopPanel(visible = showBench, onDismiss = { showBench = false }) { BenchPanel() }
    PopPanel(visible = showCaps, onDismiss = { showCaps = false }) { CapabilityPanel { showCaps = false; onOpen(it) } }
    PopPanel(visible = showCheck, onDismiss = { showCheck = false }) { SelfCheckPanel() }
    PopPanel(visible = showSetup, onDismiss = { showSetup = false }) { KeepSetupPanel { showSetup = false } }
    if (term.isNotEmpty()) {
        for ((title, items) in sections) EntryGroup(title, items)
    } else {
        @Composable fun group(title: String, vararg except: String) = EntryGroup(title, sections.firstOrNull { it.first == title }?.second.orEmpty().filter { it.title !in except })
        when (view) {
            "tools" -> { group("扩展"); group("制作"); group("开发") }
            "help" -> group("帮助与关于")
            "look" -> {}
            else -> {
                val ready = remember(refreshTick) { CapabilityStatus.rows(context).let { l -> l.count { it.ready } to l.size } }
                val advanced = remember(refreshTick) { app.fds.tools.shizuku.ShizukuShell.ready() }; val keys = remember(showWallet) { KeyWallet.load(context).size }
                val model = remember(showWallet, refreshTick) { try { currentAiLabel(context, (context.applicationContext as FdsApp).core) } catch (e: Throwable) { "" } }
                Split({ m -> ModelCard(model.ifBlank { "未接入 AI" }, m) { onOpen("model") } },
                    { m -> TileBox(m, "系统授权", 14.dp, Alignment.Start, { onOpen("system") }) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { if (androidx.compose.ui.platform.LocalConfiguration.current.let { it.screenWidthDp >= 380 * it.fontScale }) GlyphIcon(Glyph.phone, LocalSkin.current.primary, 22); Text("系统授权", style = Type.bodyStrong, maxLines = 1) }
                        Text("${ready.first} / ${ready.second} 项可用", Modifier.padding(top = 4.dp), style = Type.small, color = Color(LocalSkin.current.muted), maxLines = 1) } },
                    { m -> NumTile("密钥", keys.toString(), m, label = "密钥管理，API 密钥") { showWallet = true } },
                    { m -> NumTile(if (advanced) "高级权限" else "未运行", null, m, Glyph.shield, advanced, "高级权限：" + if (advanced) "可用" else "未运行") { onOpen("shizuku") } })
                group("安全", "系统授权", "高级权限"); group("文件与数据")
                EntryGroup("通用", listOf(
                    Entry(Glyph.look, "外观与通用", when (Look.mode) { "night" -> "深色"; "system" -> "跟随系统"; else -> "浅色" } + " · 悬浮球、操作提示、任务限制") { onOpen("look") },
                    Entry(Glyph.info, "帮助与关于", "当前版本 " + BuildConfig.VERSION_NAME) { onOpen("help") }))
            }
        }
    }
    val look = matches("外观 主题 配色 皮肤")
    val updates = matches("版本 更新 公告 检查升级")
    val common = matches("常用 悬浮球 语音输入 长按"); val hints = matches("操作提示 拟人化点击 滑动 边缘光效")
    val token = matches("Hugging Face 令牌 hf_")
    val limits = matches("任务限制 步数 时间 分钟")
    val appearance = matches("外观 动画 背景 头像 省电")
    if (sections.isEmpty() && !listOf(permissions, look, updates, common, token, limits, appearance, hints).any { it })
        Text("未找到相关设置，请使用更短的关键词。")

    if (updates && (term.isNotEmpty() || view == "device" || view == "help")) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("版本", style = Type.bodyStrong)
        SkinCard { UpdateCard(); SkinLink("更新公告", value = "各版本更新内容", icon = Glyph.records) { onOpen("notes") } }
    }
    // 「外观与通用」子页或搜索时才显示下面这些
    val more = term.isNotEmpty() || sub == "look"
    if (!more) return
    if (look) LookPicker()
    if (common) FdsCard {
        Text("常用", style = MaterialTheme.typography.titleMedium)
        SwitchRow("悬浮球（可在其他应用中唤起${PersonaStore.shown}）", ballOn) { onBall(it) }
        if (ballOn) SwitchRow("长按${PersonaStore.shown}进行语音输入", voiceOn) { onVoice(it) }
    }

    if (hints) OperationHints()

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

/** 手机里的智能体和外部 AI，现在各是什么级别。 */
internal fun agentLevels(c: Context, prefs: android.content.SharedPreferences): List<app.fds.core.cage.CageNetworkPolicy.Level> = Characters.ids(prefs).map { CageAccess.effective(c, Principals.localId(it)) } +
    (try { app.fds.relay.ExternalPairing.current.connections().map { CageAccess.effective(c, Principals.externalId(it.id)) } } catch (e: Exception) { emptyList() })

/** 定时任务和工作流现在有几个。 */
internal fun schedSummary(c: Context, none: String = "定时执行任务；常用任务可保存为工作流"): String { val flows = app.fds.Workflows.load(c); val own = flows.map { it.schedId }.toSet(); val n = Sched.load(c).count { it.id !in own }
    return if (n + flows.size == 0) none else "定时 $n 个 · 工作流 ${flows.size} 个" }

/** 定时任务和工作流在同一页：到点做的、一键做的、上一次做得怎样。 */
@Composable
internal fun SchedPage(onBack: () -> Unit, onRun: (String) -> Unit) = SkinPage("定时任务", onBack) { Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
    WorkflowRunHost(); SchedCard(withFlows = false); WorkflowCard(onRun = onRun)
} }

/** 「智能体」页列表下面：和所有智能体有关的入口。 */
@Composable
internal fun AgentLinks(refreshTick: Int, onOpen: (String) -> Unit) {
    val c = LocalContext.current; val prefs = remember { c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }; var devices by remember { mutableStateOf(false) }
    val levels = remember(refreshTick) { agentLevels(c, prefs) }
    if (devices) DevicesPage { devices = false }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { Text("管理", style = Type.bodyStrong); SkinCard {
        SkinLink("权限管理", value = levels.groupingBy { it }.eachCount().toSortedMap(compareByDescending { it }).entries.joinToString(" · ") { (l, n) -> CageAccess.code(l) + " $n 个" }, icon = Glyph.shield, first = true) { onOpen("toolbox") }
        SkinLink("外部 AI 连接", value = app.fds.relay.relaySummaryState(c).let { if (it.length > 14) it.substringBefore(" · ") else it }, icon = Glyph.plug) { onOpen("relay") }
        SkinLink("我的设备", value = remember(refreshTick, devices) { devicesSummary(c, "未配对") }.let { if (it.length > 14) it.substringBefore(" · ") else it }, icon = Glyph.phone) { devices = true }
        SkinLink("AI 团队", value = remember(refreshTick) { teamLabel(c) }.let { if (it.length > 14) it.substringBefore(" · ") else it }, icon = Glyph.people) { onOpen("team") }
        SkinLink("记忆", "人设、固定规则、AI 记录的信息", icon = Glyph.me) { onOpen("memory") }
    } }
}
