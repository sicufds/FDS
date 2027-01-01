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

/** 权限管理：每个智能体一行，点进去是它自己的权限页。 */
@Composable
internal fun AgentRightsPage(onBack: () -> Unit) {
    app.fds.ProtectSelf()
    androidx.activity.compose.BackHandler { onBack() }
    SkinHead("权限管理", onBack)
    PrincipalsSection()
}

/** 系统授权：安卓给没给、去哪里开，以及防误触。不决定智能体能做什么。 */
@Composable
internal fun SystemPage(refreshTick: Int, personalTick: Int, onBack: () -> Unit, onAskPersonal: () -> Unit) {
    app.fds.ProtectSelf()
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    val allFilesOk = remember(refreshTick) { app.fds.tools.files.FsGuard.hasAllFilesPermission() }
    val contactsOk = remember(personalTick, refreshTick) { app.fds.tools.device.PersonalPerms.contacts(context) }
    val calendarOk = remember(personalTick, refreshTick) { app.fds.tools.device.PersonalPerms.calendar(context) }
    var own by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler { onBack() }
    SkinHead("系统授权", onBack)
    Text("此处仅表示手机是否允许 FDS 使用。智能体能做什么，由各自的权限页决定。", style = Type.small, color = Color(LocalSkin.current.muted))
    SkinCard { Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) { CapabilityStatusSection { FdsNav.open(context, it) } } }
    SkinCard {
        SkinLink("所有文件访问", "使用手机文件时需要", value = if (allFilesOk) "已授权" else "前往授权", first = true, waiting = !allFilesOk) { openAllFiles(context) }
        SkinLink("通讯录与日程", "查询联系人和日程时需要，内容仅在必要时发送至所用 AI", value = if (contactsOk && calendarOk) "已授权" else if (contactsOk || calendarOk) "部分授权" else "前往授权") { if (!contactsOk || !calendarOk) onAskPersonal() }
        SkinLink("账户归属", remember(own) { OwnAccounts.summary(prefs) }) { own = true }
    }
    ProtectCard()
    PopPanel(visible = own, onDismiss = { own = false }) { OwnAccountsPanel() }
}

/** 点击的方式，以及 AI 操作手机时怎么提示。 */
@Composable
internal fun OperationHints() {
    val context = LocalContext.current; val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var human by remember { mutableStateOf(prefs.getBoolean("human_touch", true)) }; var glow by remember { mutableStateOf(prefs.getBoolean(WorkingGlow.KEY, true)) }
    SkinCard {
        SkinSwitch("拟人化点击滑动", "位置和速度带随机偏差", human, true) { human = it; prefs.edit().putBoolean("human_touch", it).apply() }
        SkinSwitch("显示操作提示", "AI 操作手机时显示屏幕边缘光效和顶部提示，完成后通知", glow) { glow = it; prefs.edit().putBoolean(WorkingGlow.KEY, it).apply() }
    }
}
