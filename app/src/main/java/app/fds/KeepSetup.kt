package app.fds

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.fds.launcher.BuiltInShell
import app.fds.relay.LinkKeeper
import app.fds.tools.screen.A11yHealth
import kotlinx.coroutines.delay

/**
 * 一键设置：让 FDS 稳定运行要开的系统设置，点一次开始，缺哪项就打开哪项的系统页面，返回后自动接着下一项。
 * 开关只能由用户在系统页面里亲手打开，这里只负责带路和核对，不替用户点。
 */
internal object KeepSetup {
    /** how：打开系统页面时屏幕下方提示的那一句。 */
    data class Step(val id: String, val name: String, val why: String, val how: String, val done: Boolean)

    const val AUTOSTART = "autostart"
    /** 系统不告诉应用自启动开没开，只能由用户确认。 */
    private const val SURE = "keep_autostart_sure"

    /** 各品牌的自启动管理页，按顺序试。页面被系统改名或不许打开时，退回应用信息页。 */
    fun autostartPages(brand: String): List<Pair<String, String>> { val b = brand.lowercase(); fun has(vararg x: String) = x.any { it in b }
        fun manager(p: String) = listOf("startupmgr.ui.StartupNormalAppListActivity", "appcontrol.activity.StartupAppControlActivity", "optimize.process.ProtectActivity").map { p to "$p.$it" }
        return when {
            has("honor") -> manager("com.hihonor.systemmanager") + manager("com.huawei.systemmanager")
            has("huawei") -> manager("com.huawei.systemmanager")
            has("xiaomi", "redmi", "poco") -> listOf("com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity")
            has("oppo", "realme", "oneplus") -> listOf("com.oplus.safecenter" to "com.oplus.safecenter.startupapp.StartupAppListActivity", "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity")
            has("vivo", "iqoo") -> listOf("com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity")
            else -> emptyList()
        } }
    fun autostartHow(brand: String): String { val b = brand.lowercase()
        return if ("huawei" in b || "honor" in b) "找到 FDS，关闭「自动管理」，并开启自启动、关联启动和后台活动" else "找到 FDS，允许自启动和后台运行" }
    private val brand get() = Build.MANUFACTURER + " " + Build.BRAND

    /** 还要去的下一项：没开、这一轮也没去过。去过却没开的不反复打开，留给用户决定。 */
    fun next(all: List<Step>, been: Set<String>): Step? = all.firstOrNull { !it.done && it.id !in been }

    fun look(c: Context): List<Step> = buildList {
        val nm = c.getSystemService(NotificationManager::class.java)
        add(Step("post", "通知", "显示运行状态和需要您确认的事项", "请允许 FDS 发送通知", nm.areNotificationsEnabled()))
        add(Step("battery", "后台不受省电限制", "息屏后保持连接，并能准时自动恢复", "请选择「允许」", LinkKeeper.unlimited(c) && !limited(c)))
        if (autostartPages(brand).isNotEmpty()) add(Step(AUTOSTART, "自启动与后台活动", "FDS 被系统关闭后可自动恢复。" + autostartHow(brand), autostartHow(brand), prefs(c).getBoolean(SURE, false)))
        add(Step("overlay", "悬浮窗", "在其他应用中显示确认窗口", "找到 FDS，开启「显示在其他应用上层」", Settings.canDrawOverlays(c)))
        val a = A11yHealth.state(c)
        add(Step("a11y", "无障碍服务", if (a == A11yHealth.BROKEN) "开关已开启，但服务已停止，需关闭后重新开启" else "读取屏幕和点击",
            if (a == A11yHealth.BROKEN) "请将 FDS 的开关关闭，再重新开启" else "请开启 FDS 的开关", a == A11yHealth.OK))
    }
    fun missing(c: Context) = look(c).count { !it.done }
    fun sure(c: Context, yes: Boolean) = prefs(c).edit().putBoolean(SURE, yes).apply()

    private fun prefs(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    private fun limited(c: Context) = try { c.getSystemService(ActivityManager::class.java).isBackgroundRestricted } catch (_: Exception) { false }
    private fun go(c: Context, i: Intent) = try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (_: Exception) { false }
    private fun info(c: Context) = go(c, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.packageName)))

    /** 返回有没有打开。系统页面和应用信息页都打不开时为 false，由页面说明并继续下一项。 */
    fun open(c: Context, s: Step): Boolean {
        val ok = when (s.id) {
            "post" -> go(c, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName)) || info(c)
            "battery" -> if (LinkKeeper.unlimited(c)) info(c) else LinkKeeper.ask(c) || info(c)
            AUTOSTART -> autostartPages(brand).any { (p, a) -> go(c, Intent().setComponent(ComponentName(p, a))) } || info(c)
            "overlay" -> go(c, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + c.packageName))) || info(c)
            "a11y" -> A11yHealth.openSettings(c) || info(c)
            else -> false
        }
        if (ok) Toast.makeText(c, s.how, Toast.LENGTH_LONG).show(); return ok
    }
}

@Composable
internal fun KeepSetupPanel(onClose: () -> Unit) {
    val c = LocalContext.current
    var items by remember { mutableStateOf(KeepSetup.look(c)) }
    var running by remember { mutableStateOf(false) }
    var been by remember { mutableStateOf(emptySet<String>()) }
    /** 刚打开、还没返回的那一项。 */
    var at by remember { mutableStateOf("") }
    /** 自启动那一项返回后，等用户说开没开。 */
    var asking by remember { mutableStateOf(false) }
    var turn by remember { mutableIntStateOf(0) }
    /** 系统页面打不开的。 */
    var shut by remember { mutableStateOf(emptySet<String>()) }
    fun back() { val was = at; if (was.isEmpty()) return; at = ""; if (was == KeepSetup.AUTOSTART) asking = true else if (running) turn++ }

    val post = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { back() }
    var asked by remember { mutableStateOf(false) }
    fun visit(s: KeepSetup.Step) {
        at = s.id; been = been + s.id
        // 第一次用系统的询问窗口；拒绝过的系统不再弹，改为打开通知设置
        if (s.id == "post" && !asked && Build.VERSION.SDK_INT >= 33 && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) { asked = true; post.launch(Manifest.permission.POST_NOTIFICATIONS) }
        else if (!KeepSetup.open(c, s)) { at = ""; shut = shut + s.id; if (running) turn++ }   // 没离开过 FDS，等不到「返回」，自己接着下一项
    }
    LaunchedEffect(turn) {
        if (turn == 0) return@LaunchedEffect
        delay(900)   // 无障碍服务打开后要片刻才连上
        items = KeepSetup.look(c)
        if (!running) return@LaunchedEffect
        val s = KeepSetup.next(items, been)
        if (s == null) running = false else visit(s)
    }
    LaunchedEffect(Unit) { while (true) { delay(1500); items = KeepSetup.look(c) } }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        // 先离开过才算返回：刚点开、系统页面还没盖上来时不算
        var left = false
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_PAUSE) left = true else if (e == Lifecycle.Event.ON_RESUME && left) { left = false; back() } }
        owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) }
    }

    val left = items.count { !it.done }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("一键设置", style = MaterialTheme.typography.titleMedium)
        Text(if (left == 0) "全部设置已完成" else if (running) "正在设置，剩余 $left 项。返回 FDS 后将自动继续" else "有 $left 项需要设置。点击开始后，将依次打开对应的系统页面，返回后自动进入下一项。",
            style = MaterialTheme.typography.bodyMedium, color = if (left == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
        if (asking) FdsCard {
            Text("是否已为 FDS 开启自启动和后台活动？", style = MaterialTheme.typography.titleSmall)
            Text("系统不提供该项的查询方式，需由您确认。", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { asking = false; KeepSetup.sure(c, true); items = KeepSetup.look(c); if (running) turn++ }) { Text("已开启") }
                TextButton(onClick = { asking = false; KeepSetup.sure(c, false); if (running) turn++ }) { Text("暂不设置") }
            }
        }
        for (s in items) Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text((if (s.done) "✓ " else "✕ ") + s.name, style = MaterialTheme.typography.bodyMedium, color = if (s.done) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
                if (!s.done && s.id in shut) Text("系统页面未能打开，请在手机「设置」中搜索「FDS」手动设置", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                if (!s.done) Text(s.why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!s.done || s.id == KeepSetup.AUTOSTART) TextButton(onClick = { running = false; asking = false; visit(s) }) { Text(if (s.done) "查看" else "前往设置") }
        }
        // 用过的高级权限停了：启动要在它自己的页面里做，不混进自动流程
        if (BuiltInShell.supported && BuiltInShell.state() == BuiltInShell.State.OFF) Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("高级权限服务未运行", style = MaterialTheme.typography.bodyMedium)
                Text("可选。重启手机或服务被系统关闭后，需重新启动。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { onClose(); FdsNav.open(c, "shizuku") }) { Text("前往启动") }
        }
        Text("建议在最近任务中下拉锁定 FDS，避免被一键清理。内存不足时系统仍可能关闭 FDS，完成以上设置后可自动恢复。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (running) Button(onClick = { running = false }) { Text("停止") }
            else if (left > 0) Button(onClick = { been = emptySet(); shut = emptySet(); asking = false; running = true; turn++ }) { Text("开始设置") }
            TextButton(onClick = onClose) { Text(if (left == 0) "完成" else "关闭") }
        }
    }
}

/** 放在别的页面里的入口。 */
@Composable
internal fun KeepSetupButton(text: String = "一键设置") {
    var show by remember { mutableStateOf(false) }
    TextButton(onClick = { show = true }) { Text(text) }
    PopPanel(visible = show, onDismiss = { show = false }) { KeepSetupPanel { show = false } }
}
