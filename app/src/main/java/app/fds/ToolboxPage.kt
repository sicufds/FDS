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

/** 「工具箱」页（从 MainActivity 的 HomeScreen 拆出来）。能做什么由各智能体的权限页决定，这里列出入口和系统授权。 */
@Composable
internal fun ToolboxPage(
    refreshTick: Int, overlayGranted: Boolean, personalTick: Int, onBack: () -> Unit,
    onShowFiles: () -> Unit, onAskPersonal: () -> Unit, onRun: (String) -> Unit
) {
    app.fds.ProtectSelf()
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    val allFilesOk = remember(refreshTick) { app.fds.tools.files.FsGuard.hasAllFilesPermission() }
    var humanTouch by remember { mutableStateOf(prefs.getBoolean("human_touch", true)) }
    var workGlow by remember { mutableStateOf(prefs.getBoolean(WorkingGlow.KEY, true)) }
    androidx.activity.compose.BackHandler { onBack() }
    SkinHead("AI 权限", onBack)
    PrincipalsSection()
    var toolSel by remember { mutableStateOf("") }
    run {
        val TI1 = androidx.compose.material.icons.Icons.Outlined
        EntryGroup("设备与账户", listOf(
            Entry(TI1.AccountCircle, "账户归属", remember(toolSel) { OwnAccounts.summary(prefs) }) { toolSel = "own" },
            Entry(TI1.Person, "通讯录与日程", "联系人、日程访问") { toolSel = "personal" }
        ))
    }
    ProtectCard()
    val contactsOk = remember(personalTick) { app.fds.tools.device.PersonalPerms.contacts(context) }
    val calendarOk = remember(personalTick) { app.fds.tools.device.PersonalPerms.calendar(context) }
    PopPanel(visible = toolSel.isNotEmpty(), onDismiss = { toolSel = "" }) {
        when (toolSel) {
            "own" -> OwnAccountsPanel()
            "icons" -> IconLabelCard()
            "recipes" -> RecipesPanel()
            "myfiles" -> MyFilesPanel()
            "personal" -> {
                PanelTitle("通讯录和日程")
                Text("允许 AI 查询联系人和日程（每次查询均需确认，内容仅在必要时发送至您选择的 AI）。通讯录：" +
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
    SkinSection("系统授权", "仅表示手机是否允许 FDS 使用，不决定智能体能做什么。") {
        SkinCard { Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) { CapabilityStatusSection { FdsNav.open(context, it) } } }
        if (!allFilesOk) { Spacer(Modifier.height(10.dp)); SkinCard { SkinLink("所有文件访问", "使用手机文件时需要", value = "前往授权", first = true, waiting = true) { openAllFiles(context) } } }
    }
    SkinSection("操作提示") { SkinCard {
        SkinSwitch("拟人化点击滑动", "位置和速度带随机偏差", humanTouch, true) { humanTouch = it; prefs.edit().putBoolean("human_touch", it).apply() }
        SkinSwitch("显示操作提示", "AI 操作手机时显示屏幕边缘光效和顶部提示，完成后通知", workGlow) { workGlow = it; prefs.edit().putBoolean(WorkingGlow.KEY, it).apply() }
    } }
    var recycleTick by remember { mutableStateOf(0) }; var showBin by remember { mutableStateOf(false) }
    if (showBin) RecyclePage { showBin = false; recycleTick++ }
    val recycleN = remember(recycleTick, refreshTick) { app.fds.tools.files.FsGuard.recycleCount(context) }
    if (recycleN > 0) { Spacer(Modifier.height(20.dp)); SkinCard { SkinLink("回收站", "删除的文件保留 30 天", value = "$recycleN 项", first = true) { showBin = true } } }
}
