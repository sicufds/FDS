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
import androidx.compose.material.icons.outlined.Build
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

/** 「工具箱」页（从 MainActivity 的 HomeScreen 拆出来）。开关都直接读写 fds_prefs；改完通过 onPermsChanged 让主界面重新读一遍。 */
@Composable
internal fun ToolboxPage(
    refreshTick: Int, overlayGranted: Boolean, personalTick: Int, onBack: () -> Unit,
    onShowFiles: () -> Unit, onAskPersonal: () -> Unit, onRun: (String) -> Unit, onPermsChanged: () -> Unit
) {
    app.fds.ProtectSelf()
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var tierTick by remember { mutableStateOf(0) }
    val tierNow = if (tierTick >= 0) Tiers.current(prefs) else ""
    val allFilesOk = remember(refreshTick) { app.fds.tools.files.FsGuard.hasAllFilesPermission() }
    var filesMode by remember { mutableStateOf(prefs.getString("files_mode", "off") ?: "off") }
    var allowWeb by remember { mutableStateOf(prefs.getBoolean("allow_web", true)) }
    var allowStage by remember { mutableStateOf(prefs.getBoolean("allow_stage", false)) }
    var allowRead by remember { mutableStateOf(prefs.getBoolean("allow_read", false)) }
    var allowType by remember { mutableStateOf(prefs.getBoolean("allow_type", false)) }
    var allowTouch by remember { mutableStateOf(prefs.getBoolean("allow_touch", false)) }
    var allowOcr by remember { mutableStateOf(prefs.getBoolean("allow_ocr", false)) }
    var allowSettings by remember { mutableStateOf(prefs.getBoolean("allow_settings", false)) }
    var allowClipboard by remember { mutableStateOf(prefs.getBoolean("allow_clipboard", false)) }
    var allowNotif by remember { mutableStateOf(prefs.getBoolean("allow_notif", false)) }
    var humanTouch by remember { mutableStateOf(prefs.getBoolean("human_touch", true)) }
    var workGlow by remember { mutableStateOf(prefs.getBoolean(WorkingGlow.KEY, true)) }
    var showAdvanced by remember { mutableStateOf(false) }
    var showCustom by remember { mutableStateOf(false) }
    var confirmAll by remember { mutableStateOf(false) }
    // 这页改了哪个开关，主界面（工作台上的提示、新手引导）跟着更新
    androidx.compose.runtime.LaunchedEffect(allowRead, allowType, allowTouch, allowOcr, allowSettings, allowClipboard, allowNotif, allowWeb, allowStage, filesMode) { onPermsChanged() }
    fun applyTier(id: String) {
        Tiers.apply(prefs, id)
        tierTick++
        allowRead = prefs.getBoolean("allow_read", false)
        allowType = prefs.getBoolean("allow_type", false)
        allowTouch = prefs.getBoolean("allow_touch", false)
        allowOcr = prefs.getBoolean("allow_ocr", false)
        allowSettings = prefs.getBoolean("allow_settings", false)
        allowClipboard = prefs.getBoolean("allow_clipboard", false)
        allowNotif = prefs.getBoolean("allow_notif", false)
        allowWeb = prefs.getBoolean("allow_web", true)
        allowStage = prefs.getBoolean("allow_stage", false)
        filesMode = prefs.getString("files_mode", "off") ?: "off"
        if ((id == Tiers.FULL || id == Tiers.ALL) && !app.fds.tools.files.FsGuard.hasAllFilesPermission()) {
            try {
                context.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + context.packageName)))
            } catch (e: Exception) {
                context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        }
    }
    androidx.activity.compose.BackHandler { onBack() }
    SkinHead("AI 权限", onBack)
    WorkflowRunHost()
    PrincipalsSection()
    var toolSel by remember { mutableStateOf("") }
    run {
        val TI1 = androidx.compose.material.icons.Icons.Outlined
        EntryGroup("设备与账户", listOf(
            Entry(TI1.AccountCircle, "账户归属", remember(toolSel) { OwnAccounts.summary(prefs) }) { toolSel = "own" },
            Entry(TI1.Person, "通讯录与日程", "联系人、日程访问") { toolSel = "personal" }
        ))
    }
    // 谁被默认允许了什么
    var grantTick by remember { mutableStateOf(0) }
    val grants = remember(grantTick) { app.fds.AgentGrants.all(context) }
    FdsCard {
        Text("已默认允许", style = MaterialTheme.typography.titleMedium)
        if (grants.isEmpty()) Text("还没有。在权限管理里选一个外部智能体，可以添加不再询问的工具。",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        for ((agent, list) in grants.groupBy { it.agent }) {
            Text(agent, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
            for (g in list) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(g.tool, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { app.fds.AgentGrants.remove(context, g.agent, g.tool); grantTick++ }) { Text("取消") }
            }
        }
        if (grants.isNotEmpty()) TextButton(onClick = { app.fds.AgentGrants.clear(context); grantTick++ }) {
            Text("全部清空", color = MaterialTheme.colorScheme.error)
        }
    }
    ProtectCard()
    TextButton(onClick = { showCustom = !showCustom }) {
        Text(if (showCustom || tierNow == Tiers.CUSTOM) "收起逐项设置" else "逐项设置（高级）", style = MaterialTheme.typography.bodySmall)
    }
    if (confirmAll) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmAll = false },
            title = { Text("开启「完全控制」？") },
            text = {
                Text(
                    "会放开：看屏幕、点击、打字、调系统设置、剪贴板、通知、文件管理、联网、桌面特效，仅返回和滚动可跳过动作确认。\n\n" +
                        "不会变：AI 不替你输入密码；付款、发送由你按；银行和支付页拦截；删除文件进回收站；系统核心文件和输入法等受保护；" +
                        "含“删除/支付”等字样的动作、root 命令、卸载应用仍然会先问你。\n\n" +
                        "Root 和 Shizuku 仍在高级权限页单独开。随时可以在这里改回别的档。"
                )
            },
            confirmButton = { TextButton(onClick = { applyTier(Tiers.ALL); confirmAll = false }) { Text("我明白，开启") } },
            dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("取消") } }
        )
    }
    val contactsOk = remember(personalTick) { app.fds.tools.device.PersonalPerms.contacts(context) }
    val calendarOk = remember(personalTick) { app.fds.tools.device.PersonalPerms.calendar(context) }
    PopPanel(visible = toolSel.isNotEmpty(), onDismiss = { toolSel = "" }) {
        when (toolSel) {
            "own" -> OwnAccountsPanel()
            "wf" -> WorkflowCard(onRun = { t -> toolSel = ""; onRun(t) })
            "apps" -> AppAccessCard(prefs)
            "icons" -> IconLabelCard()
            "recipes" -> RecipesPanel()
            "myfiles" -> MyFilesPanel()
            "personal" -> {
                PanelTitle("通讯录和日程")
                Text("让 AI 能查联系人电话、查日程（每次查都会先问你，内容只在需要时发给你选的 AI）。通讯录：" +
                    (if (contactsOk) "已授权" else "未授权") + "；日程：" + (if (calendarOk) "已授权" else "未授权"),
                    style = MaterialTheme.typography.bodySmall)
                if (!contactsOk || !calendarOk) {
                    TextButton(onClick = {
                        onAskPersonal()
                    }) { Text("授权通讯录和日程") }
                }
            }
        }
    }
    if (showCustom || tierNow == Tiers.CUSTOM) {
    FdsCard {
        TitleHint("文件管理", "让 AI 能整理、复制、移动文件，或帮你把文件分享出去（发送由你按）。删除不会真删，只是进回收站，30 天内可恢复。AI 碰不到其他应用的数据。读取、写入、移动、删除每次都会先问你。")
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val modes = listOf("off" to "关闭", "folders" to "部分文件夹", "all" to "所有文件")
            for ((id, label) in modes) {
                TextButton(onClick = {
                    filesMode = id
                    prefs.edit().putString("files_mode", id).apply()
                    if (id != "off" && !app.fds.tools.files.FsGuard.hasAllFilesPermission()) {
                        try {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    Uri.parse("package:" + context.packageName)
                                )
                            )
                        } catch (e: Exception) {
                            context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                        }
                    }
                }) { Text(if (filesMode == id) "✓ $label" else label) }
            }
        }
        if (filesMode != "off" && !allFilesOk) {
            Text("还没有授予系统的“所有文件访问”权限。点上面任意档位会跳转到系统页，打开 FDS 的开关即可。回到这里会自动刷新。", style = MaterialTheme.typography.bodySmall)
        }
        if (filesMode == "folders") {
            // 1.9.175：以前只能从 6 个固定名字里选，MyDocuments 这类自己建的文件夹根本选不了。现在列出手机存储里真实的文件夹。
            val realDirs = remember(refreshTick, allFilesOk) {
                if (allFilesOk) app.fds.tools.files.PhonePaths.directories(app.fds.tools.files.FsGuard.root()).sortedBy { it.lowercase() }
                else emptyList()
            }
            var filesDirs by remember(realDirs) {
                mutableStateOf(app.fds.tools.files.PhonePaths.allowed(
                    prefs.getStringSet("files_dirs", setOf("Download")).orEmpty(), realDirs,
                    prefs.getBoolean("files_dirs_exact", false)))
            }
            fun label(name: String): String {
                val left = name.length - name.trimStart().length
                val right = name.length - name.trimEnd().length
                return if (left + right == 0) name else "「$name」（开头空白 $left，末尾空白 $right）"
            }
            if (realDirs.any { it != it.trim() })
                Text("首尾空格属于文件夹名称。旧授权有歧义时，请重新选择。")
            Text(if (filesDirs.isEmpty()) "还没选文件夹，点下面的名字就能授权：" else "已授权：" + filesDirs.sorted().joinToString("、") { label(it) } + "（再点一下取消）",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            for (rowNames in (realDirs + filesDirs).distinct().chunked(3)) Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                for (name in rowNames) {
                    TextButton(onClick = {
                        filesDirs = if (name in filesDirs) filesDirs - name else filesDirs + name
                        prefs.edit().putStringSet("files_dirs", filesDirs).putBoolean("files_dirs_exact", true).apply()
                        android.widget.Toast.makeText(context, (if (name in filesDirs) "已授权 " else "已取消 ") + label(name), android.widget.Toast.LENGTH_SHORT).show()
                    }) { Text(if (name in filesDirs) "✓ ${label(name)}" else label(name)) }
                }
            }
        }
        if (filesMode == "all") {
            Text("“所有文件”指手机存储（/sdcard）里的全部内容，仍然碰不到 Android 文件夹（其他应用的数据）。", style = MaterialTheme.typography.bodySmall)
        }
        var recycleTick by remember { mutableStateOf(0) }
        val recycleN = remember(recycleTick, refreshTick) { app.fds.tools.files.FsGuard.recycleCount(context) }
        if (recycleN > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("回收站里有 $recycleN 项", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = {
                    app.fds.tools.files.FsGuard.recycleDir(context).deleteRecursively()
                    recycleTick++
                }) { Text("清空回收站") }
            }
        }
    }
    FdsCard {
        Text("联网查资料", style = MaterialTheme.typography.titleMedium)
        SwitchRow("允许 AI 读取公开网页文字（查天气、新闻、资料）。只读公开网页、不带任何登录信息、不能访问局域网；每次读取的网址都会写进日志；读到的文字会发给你选的云端 AI。", allowWeb) {
            allowWeb = it
            prefs.edit().putBoolean("allow_web", it).apply()
        }
    }
    FdsCard {
        Text("桌面特效", style = MaterialTheme.typography.titleMedium)
        SwitchRow("允许 AI 在桌面放特效、摆棋盘（樱花、落雪、星光、烟花；特效不挡手指，右上角有 ✕ 可随时收起，最长 20 秒；支付、银行、系统设置页不显示）", allowStage) {
            allowStage = it
            prefs.edit().putBoolean("allow_stage", it).apply()
            if (it && !overlayGranted) {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + context.packageName)
                    )
                )
            }
        }
        if (allowStage) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = {
                    app.fds.stage.Stage.show(context, "sakura", 8, "试一试")
                }) { Text("试看：樱花") }
                TextButton(onClick = {
                    app.fds.stage.Stage.show(context, "fireworks", 8, "试一试")
                }) { Text("试看：烟花") }
            }
        }
    }
    FdsCard {
    // ---- AI 能做什么 ----
    Text("AI 能做什么", style = MaterialTheme.typography.titleMedium)
    val screenAll = allowRead && allowType && allowTouch && allowOcr
    val deviceAll = allowSettings && allowClipboard && allowNotif
    SwitchRow("操作屏幕（读屏、打字、点击滑动、截图识别）", screenAll) { on ->
    allowRead = on
    allowType = on
    allowTouch = on
    allowOcr = on
    prefs.edit()
    .putBoolean("allow_read", on)
    .putBoolean("allow_type", on)
    .putBoolean("allow_touch", on)
    .putBoolean("allow_ocr", on)
    .apply()
    }
    SwitchRow("使用手机功能（系统设置、剪贴板、通知栏）", deviceAll) { on ->
    allowSettings = on
    allowClipboard = on
    allowNotif = on
    prefs.edit()
    .putBoolean("allow_settings", on)
    .putBoolean("allow_clipboard", on)
    .putBoolean("allow_notif", on)
    .apply()
    }
    Text(
    "点击屏幕每次都会先弹窗问你；读取剪贴板每次也会问你。银行、支付类应用不会被读取或点击。",
    style = MaterialTheme.typography.bodySmall
    )
    ExpandHeader(showAdvanced, if (showAdvanced) "收起高级设置" else "高级：逐项设置") { showAdvanced = !showAdvanced }
    androidx.compose.animation.AnimatedVisibility(
    visible = showAdvanced,
    enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(300)) + androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(300)),
    exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(200)) + androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(200))
    ) {
    Column {
    SwitchRow("拟人点击滑动（落点、速度有随机误差，像真人手指）", humanTouch) {
    humanTouch = it
    prefs.edit().putBoolean("human_touch", it).apply()
    }
    SwitchRow("AI 操作手机时屏幕边缘发光、顶上提示“AI 正在操作手机”，做完会告诉你", workGlow) {
    workGlow = it
    prefs.edit().putBoolean(WorkingGlow.KEY, it).apply()
    }
    SwitchRow("读取屏幕文字", allowRead) {
    allowRead = it
    prefs.edit().putBoolean("allow_read", it).apply()
    }
    SwitchRow("在输入框打字", allowType) {
    allowType = it
    prefs.edit().putBoolean("allow_type", it).apply()
    }
    SwitchRow("点击、滑动屏幕", allowTouch) {
    allowTouch = it
    prefs.edit().putBoolean("allow_touch", it).apply()
    }
    SwitchRow("截图识别屏幕（游戏、微信等读不到文字的界面；识别在手机本地，识别出的文字会发给云端 AI）", allowOcr) {
    allowOcr = it
    prefs.edit().putBoolean("allow_ocr", it).apply()
    }
    SwitchRow("调系统设置（音量、亮度、勿扰）", allowSettings) {
    allowSettings = it
    prefs.edit().putBoolean("allow_settings", it).apply()
    }
    SwitchRow("读写剪贴板", allowClipboard) {
    allowClipboard = it
    prefs.edit().putBoolean("allow_clipboard", it).apply()
    }
    SwitchRow("读取通知栏", allowNotif) {
    allowNotif = it
    prefs.edit().putBoolean("allow_notif", it).apply()
    }
    }
    }


    }
    }
}
