package app.fds

import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.ui.draw.clip
import androidx.compose.material3.Icon
import androidx.compose.material.icons.filled.PlayArrow
import android.Manifest
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.material.icons.outlined.Search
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
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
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

class MainActivity : ComponentActivity() {
    private val fdsApp by lazy { application as FdsApp }
    private var overlayGranted by mutableStateOf(false)
    private var a11yOn by mutableStateOf(false)
    private var resumeTick by mutableStateOf(0)
    private var locked by mutableStateOf(false)
    private var leftAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        locked = app.fds.account.AppLock.isOn(this)
        if (intent?.getBooleanExtra("wf_open", false) == true) app.fds.WorkflowRuns.pendingOpen.value = true
        FdsNav.take(intent)
        if (locked) window.decorView.post { unlock() }
        Look.load(this)
        setContent {
            FdsTheme {
                run {
                    if (locked) {
                        Column(
                            modifier = Modifier.fillMaxSize().padding(32.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text("FDS 已锁定", style = MaterialTheme.typography.headlineMedium)
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = { unlock() }) { Text("解锁") }
                        }
                    } else {
                        HomeScreen(fdsApp.core, fdsApp.runner, fdsApp.log, overlayGranted, a11yOn, resumeTick)
                    }
                }
            }
        }
    }

    private fun unlock() {
        app.fds.account.AppLock.prompt(this, "解锁 FDS", { locked = false }, { })
    }

    override fun onStop() {
        super.onStop()
        leftAt = System.currentTimeMillis()
    }

    override fun onStart() {
        super.onStart()
        if (app.fds.account.AppLock.isOn(this) && !locked && leftAt > 0 && System.currentTimeMillis() - leftAt > 30_000) {
            locked = true
            unlock()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("wf_open", false)) app.fds.WorkflowRuns.pendingOpen.value = true
        FdsNav.take(intent)
    }

    override fun onPause() {
        StallWatch.stop()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        StallWatch.start(fdsApp)
        overlayGranted = Settings.canDrawOverlays(this)
        a11yOn = FdsAccessibilityService.instance != null
        resumeTick++
        // Bring the floating ball back after the app was restarted.
        val prefs = getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("ball", false) && overlayGranted) {
            startForegroundService(Intent(this, FloatingBallService::class.java))
        }
        app.fds.relay.LegacyRelayCleanup.run(this)
        // 配对登录开关开着也要自动连上（更新或重启后以前不会连，AI 那边报「无法启动登录」）
        try { app.fds.relay.pair.PairingHost.sync(this) } catch (e: Exception) { }
    }
}

@Composable
internal fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    // 1.9.102：开关先问一句再改，改完提示一下
    val c = LocalContext.current
    val confirm = rememberConfirm()
    val name = shortName(label)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = { on ->
            confirm.ask(if (on) "开启「$name」？" else "关闭「$name」？", label) {
                onChange(on)
                done(c, (if (on) "已开启：" else "已关闭：") + name)
            }
        })
    }
}

private fun nowText(): String = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

@Composable
fun HomeScreen(
    core: FdsCore,
    runner: AgentRunner,
    activityLog: ActivityLog,
    overlayGranted: Boolean,
    a11yOn: Boolean,
    refreshTick: Int = 0
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE) }
    var log by remember { mutableStateOf(listOf<String>()) }
    var providerId by remember { mutableStateOf(prefs.getString("provider", "deepseek") ?: "deepseek") }
    var hasKey by remember { mutableStateOf(core.keyVault.hasKey(Providers.slot(providerId))) }
    var tab by remember { mutableStateOf(0) }
    /** 终端、收集箱、AI 权限是从哪一页打开的。 */
    var from by remember { mutableStateOf(0) }
    /** 设置里打开的是哪一组。放在这里，去看记忆、账号这些整页再回来还在原处。 */
    val settingsSub = remember { mutableStateOf("") }
    var chatOpen by remember { mutableStateOf(false) }
    var groupOpen by remember { mutableStateOf<String?>(null) }
    var noteEntry by remember { mutableStateOf(app.fds.Changelog.unseen(context)) }
    var showAllNotes by remember { mutableStateOf(false) }
    noteEntry?.let { e ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { app.fds.Changelog.markSeen(context); noteEntry = null },
            title = { Text("更新公告 · v" + e.version) },
            text = { Column(modifier = Modifier.verticalScroll(rememberScrollState())) { e.lines.forEach { Text("· $it", style = MaterialTheme.typography.bodyMedium) } } },
            confirmButton = { TextButton(onClick = { app.fds.Changelog.markSeen(context); noteEntry = null }) { Text("知道了") } },
            dismissButton = { TextButton(onClick = { app.fds.Changelog.markSeen(context); noteEntry = null; showAllNotes = true }) { Text("历史公告") } }
        )
    }
    if (showAllNotes) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showAllNotes = false },
            title = { Text("更新公告") },
            text = { Column(modifier = Modifier.verticalScroll(rememberScrollState())) { Text(app.fds.Changelog.asText(app.fds.Changelog.recent()), style = MaterialTheme.typography.bodyMedium) } },
            confirmButton = { TextButton(onClick = { showAllNotes = false }) { Text("关闭") } }
        )
    }
    if (app.fds.WorkflowRuns.pendingOpen.value) {
        WorkflowResultDialog(
            onDismiss = { app.fds.WorkflowRuns.pendingOpen.value = false },
            onOpenTools = { tab = 4; app.fds.WorkflowRuns.pendingOpen.value = false }
        )
    }
    var tierTick by remember { mutableStateOf(0) }
    val tierNow = if (tierTick >= 0) Tiers.current(prefs) else ""
    var chatRoute by remember { mutableStateOf(prefs.getString("chat_route", "cloud") ?: "cloud") }
    val allFilesOk = remember(refreshTick) { app.fds.tools.files.FsGuard.hasAllFilesPermission() }
    var filesMode by remember { mutableStateOf(prefs.getString("files_mode", "off") ?: "off") }
    var filesDirs by remember { mutableStateOf(prefs.getStringSet("files_dirs", setOf("Download")) ?: setOf("Download")) }
    var allowWeb by remember { mutableStateOf(prefs.getBoolean("allow_web", true)) }
    var allowStage by remember { mutableStateOf(prefs.getBoolean("allow_stage", false)) }
    var aiSource by remember { mutableStateOf(prefs.getString("ai_source", "cloud") ?: "cloud") }
    var modelName by remember {
        val p = Providers.byId(providerId)
        mutableStateOf(prefs.getString(if (p.id == "deepseek") "model" else "model_" + p.id, p.defaultModel) ?: p.defaultModel)
    }
    val modelReady = when (aiSource) {
        "local" -> app.fds.local.LocalModels.selectedName(context) != null
        "web" -> (prefs.getString("web_site", "") ?: "").isNotBlank()
        else -> hasKey && modelName.isNotBlank()
    }
    var allowRead by remember { mutableStateOf(prefs.getBoolean("allow_read", false)) }
    var allowType by remember { mutableStateOf(prefs.getBoolean("allow_type", false)) }
    var allowTouch by remember { mutableStateOf(prefs.getBoolean("allow_touch", false)) }
    var ballOn by remember { mutableStateOf(prefs.getBoolean("ball", false)) }
    var voiceOn by remember {
        mutableStateOf(
            prefs.getBoolean("voice", false) &&
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }
    var careOn by remember { mutableStateOf(prefs.getBoolean("care", false)) }
    var careMode by remember { mutableStateOf(prefs.getInt("care_mode", 1)) }
    var allowOcr by remember { mutableStateOf(prefs.getBoolean("allow_ocr", false)) }
    var showAdvanced by remember { mutableStateOf(false) }
    var showCustom by remember { mutableStateOf(false) }
    var confirmAll by remember { mutableStateOf(false) }
    var appReactOn by remember { mutableStateOf(prefs.getBoolean("app_react", false)) }
    var humanTouch by remember { mutableStateOf(prefs.getBoolean("human_touch", true)) }
    var workGlow by remember { mutableStateOf(prefs.getBoolean(WorkingGlow.KEY, true)) }
    var showMore by remember { mutableStateOf(false) }
    var showPerms by remember { mutableStateOf(false) }
    var allowSettings by remember { mutableStateOf(prefs.getBoolean("allow_settings", false)) }
    var allowClipboard by remember { mutableStateOf(prefs.getBoolean("allow_clipboard", false)) }
    var allowNotif by remember { mutableStateOf(prefs.getBoolean("allow_notif", false)) }
    fun applyTier(id: String) {
        if (id.isNotEmpty()) Tiers.apply(prefs, id)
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
        if (id.isNotEmpty() && (id == Tiers.FULL || id == Tiers.ALL) && !app.fds.tools.files.FsGuard.hasAllFilesPermission()) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + context.packageName))
                )
            } catch (e: Exception) {
                context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        }
    }
    val writeSettingsOk = remember(refreshTick) { Settings.System.canWrite(context) }
    val dndOk = remember(refreshTick) {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager)
            .isNotificationPolicyAccessGranted
    }
    val notifOk = remember(refreshTick) {
        (Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: "")
            .contains(context.packageName)
    }
    var showLog by remember { mutableStateOf(false) }
    var showMemory by remember { mutableStateOf(false) }
    var showAccount by remember { mutableStateOf(false) }
    var showPrivacy by remember { mutableStateOf(false) }
    var showAbout by remember { mutableStateOf(false) }
    var showBench by remember { mutableStateOf(false) }
    var showUndo by remember { mutableStateOf(false) }
    var showRitual by remember { mutableStateOf(false) }
    var showProjects by remember { mutableStateOf(false) }
    var showFiles by remember { mutableStateOf(false) }
    var showJournal by remember { mutableStateOf(false) }
    var showOnboarding by remember { mutableStateOf(!prefs.getBoolean("onboarded", false)) }
    var termsOk by remember { mutableStateOf(prefs.getBoolean("terms_ok", false)) }
    var showPersona by remember { mutableStateOf(false) }
    var charTick by remember { mutableStateOf(0) }
    var showModel by remember { mutableStateOf(false) }
    var showWebTools by remember { mutableStateOf(false) }
    var showShizuku by remember { mutableStateOf(false) }
    // 1.9.97：弹窗入口提到外层，「我的」「记录」页也能打开（以前只在行动页的「更多」里）
    var conn by remember { mutableStateOf("") }
    var logText by remember { mutableStateOf("") }
    var logFocus by remember { mutableStateOf<Pair<String, String>?>(null) }
    fun openLog(start: String? = null, title: String? = null) {
        logFocus = if (start != null && title != null) start to title else null
        logText = activityLog.readAll()
        showLog = true
    }
    var lastTask by remember { mutableStateOf(runner.currentGoal) }
    // 写了一半的任务自动存着：转屏、切走、系统回收都不丢
    var goal by remember { mutableStateOf(prefs.getString("act_draft", "") ?: "") }
    androidx.compose.runtime.LaunchedEffect(goal) { kotlinx.coroutines.delay(300); prefs.edit().putString("act_draft", goal).apply() }
    val actFiles = remember { Attachments() }
    var aiRunning by remember { mutableStateOf(runner.running) }
    var aiAnswer by remember { mutableStateOf(if (runner.running) "" else runner.lastResult) }
    // 界面切到后台再回来时可能被系统重建：以后台真正在跑的任务为准，每秒对一次
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            val r = runner.running
            if (r && !aiRunning) {
                aiRunning = true
                if (lastTask.isEmpty()) lastTask = runner.currentGoal
                aiAnswer = ""
            } else if (!r && aiRunning) {
                aiRunning = false
                if (aiAnswer.isEmpty()) aiAnswer = runner.lastResult
            }
            kotlinx.coroutines.delay(1000)
        }
    }
    // 1.9.110：fds.open 直达某一页（AI 不用回桌面找图标、点底栏）
    val navReq = FdsNav.pending.value
    androidx.compose.runtime.LaunchedEffect(navReq) {
        val w = navReq ?: return@LaunchedEffect
        FdsNav.pending.value = null
        // 1.9.121：先关掉已经打开的面板（以前开着日志时直达行动页跳不过去）
        showLog = false; logFocus = null; showBench = false; showModel = false; showMemory = false; showAbout = false
        showWebTools = false; showShizuku = false; conn = ""
        when (w) {
            "act" -> tab = 0
            "chat" -> tab = 6
            "records" -> tab = 8
            "term" -> { from = 8; tab = 7 }
            "me", "wallet", "undo", "selfcheck", "caps" -> tab = 3
            "toolbox" -> { from = 3; tab = 4 }
            "bench" -> { tab = 3; showBench = true }
            "model" -> { tab = 3; showModel = true }
            "memory" -> { tab = 3; showMemory = true }
            "about" -> { tab = 3; showAbout = true }
            "webtools" -> { tab = 3; showWebTools = true }
            "shizuku" -> { tab = 3; showShizuku = true }
            "log" -> { tab = 3; openLog() }
            "team", "relay", "wf", "env", "gh", "demo" -> { tab = 3; conn = w }
        }
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    var personalTick by remember { mutableStateOf(0) }
    val personalLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { personalTick++ }

    /** Tells the floating assistant the care-reminder settings changed (it picks a new random time). */
    fun careChanged() {
        if (ballOn && overlayGranted) {
            context.startForegroundService(
                Intent(context, FloatingBallService::class.java).setAction(FloatingBallService.ACTION_CARE_UPDATE)
            )
        }
    }

    fun restartBall() {
        if (ballOn && overlayGranted) {
            context.stopService(Intent(context, FloatingBallService::class.java))
            context.startForegroundService(Intent(context, FloatingBallService::class.java))
        }
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        voiceOn = granted
        prefs.edit().putBoolean("voice", granted).apply()
        // The floating service needs a restart to be allowed to use the microphone in the background.
        if (granted) restartBall()
    }

    fun addLog(line: String) {
        log = listOf(nowText() + "  " + line) + log
    }

    fun setBall(on: Boolean) {
        if (on) {
            if (!overlayGranted) {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + context.packageName)
                    )
                )
                return
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            prefs.edit().putBoolean("ball", true).apply()
            ballOn = true
            context.startForegroundService(Intent(context, FloatingBallService::class.java))
        } else {
            prefs.edit().putBoolean("ball", false).apply()
            ballOn = false
            context.stopService(Intent(context, FloatingBallService::class.java))
        }
    }

    fun runAi(resume: String? = null, provider: String? = null): Boolean {
        val ui = Handler(Looper.getMainLooper())
        val task = resume ?: goal
        if (runner.running) {
            // 后台还在做上一个任务：不要再开新的，也不要把它当成失败
            aiRunning = true
            if (lastTask.isEmpty()) lastTask = runner.currentGoal
            android.widget.Toast.makeText(context, "AI 还在做：" + runner.currentGoal.take(30) + "。看“执行中”卡片，或先停止它", android.widget.Toast.LENGTH_LONG).show()
            return false
        }
        if (provider != null) runner.relayTo = provider
        val started = runner.start(
            task = task,
            onEvent = { line -> ui.post { addLog(line) } },
            onDone = { answer ->
                ui.post {
                    aiAnswer = answer
                    aiRunning = false
                }
            }
        )
        if (started) {
            lastTask = task
            if (resume == null) { goal = ""; prefs.edit().remove("act_draft").apply() }
            aiRunning = true
            aiAnswer = ""
        } else if (provider != null && runner.relayTo == provider) {
            runner.relayTo = null
        }
        return started
    }

    // 终端、收集箱、AI 权限能从不同的页打开：记着从哪来，返回时回到那里
    fun visit(t: Int) { from = tab; tab = t }
    fun up() { when {
        tab == 6 && groupOpen != null -> groupOpen = null
        tab == 6 && chatOpen -> chatOpen = false
        tab in listOf(1, 4, 7) -> tab = from
        tab == 9 -> tab = 3
        else -> tab = 0
    } }
    // 系统返回键：先关二级页面，再从其它标签回首页，最后才退出 App
    val anySub = showAccount || showAbout || showJournal || showFiles || showProjects || showRitual ||
        showMemory || showShizuku || showWebTools || showModel || showPersona || showLog || terminalOpen.value
    androidx.activity.compose.BackHandler(enabled = anySub || tab != 0) {
        when {
            terminalOpen.value -> terminalOpen.value = false
            showAccount -> showAccount = false
            showAbout -> showAbout = false
            showJournal -> showJournal = false
            showFiles -> showFiles = false
            showProjects -> showProjects = false
            showRitual -> showRitual = false
            showMemory -> showMemory = false
            showShizuku -> showShizuku = false
            showWebTools -> showWebTools = false
            showModel -> {
                showModel = false
                providerId = prefs.getString("provider", "deepseek") ?: "deepseek"
                hasKey = core.keyVault.hasKey(Providers.slot(providerId))
                val p = Providers.byId(providerId)
                modelName = prefs.getString(if (p.id == "deepseek") "model" else "model_" + p.id, p.defaultModel) ?: p.defaultModel
                aiSource = prefs.getString("ai_source", "cloud") ?: "cloud"
            }
            showPersona -> showPersona = false
            showLog -> { showLog = false; logFocus = null }
            else -> up()
        }
    }

    if (terminalOpen.value) {
        TerminalScreen(running = { runner.running }) { terminalOpen.value = false }
        return
    }
    if (showAccount) {
        AccountScreen(core) { showAccount = false }
        return
    }
    if (showAbout) {
        AboutScreen(activityLog) { showAbout = false }
        return
    }
    if (showJournal) {
        JournalScreen { showJournal = false }
        return
    }
    if (showFiles) {
        FilesScreen(
            canAsk = modelReady && !aiRunning,
            onAsk = { text ->
                showFiles = false
                tab = 0
                runAi(text)
            },
            onBack = { showFiles = false }
        )
        return
    }
    if (showProjects) {
        ProjectsScreen(
            canAsk = modelReady && !aiRunning,
            onAsk = { text ->
                showProjects = false
                tab = 0
                runAi(text)
            },
            onBack = { showProjects = false }
        )
        return
    }
    if (showRitual) {
        RitualScreen(
            canAsk = modelReady && !aiRunning,
            onAsk = { text ->
                showRitual = false
                tab = 0
                runAi(text)
            },
            onBack = { showRitual = false }
        )
        return
    }
    if (showMemory) {
        MemoryScreen(core.memory) { showMemory = false }
        return
    }
    if (showShizuku) {
        ShizukuScreen(
            canStartWizard = allowRead && allowTouch && modelReady && !aiRunning,
            onStartWizard = {
                showShizuku = false
                runAi(DevAuthWizard.GOAL)
            },
            onBack = { showShizuku = false }
        )
        return
    }
    if (showWebTools) {
        WebToolsScreen { showWebTools = false }
        return
    }
    if (showModel) {
        ModelScreen(core) {
            showModel = false
            providerId = prefs.getString("provider", "deepseek") ?: "deepseek"
            hasKey = core.keyVault.hasKey(Providers.slot(providerId))
            val p = Providers.byId(providerId)
            modelName = prefs.getString(if (p.id == "deepseek") "model" else "model_" + p.id, p.defaultModel) ?: p.defaultModel
            aiSource = prefs.getString("ai_source", "cloud") ?: "cloud"
        }
        return
    }
    if (showPersona) {
        androidx.compose.runtime.key(charTick) {
            PersonaScreen(
                core.persona,
                characters = { CharactersPanel(context.applicationContext as FdsApp) { charTick++ } }
            ) { showPersona = false }
        }
        return
    }
    if (showLog) {
        LogScreen(activityLog, logFocus) { showLog = false; logFocus = null }
        return
    }

    if (!termsOk || (showOnboarding && !showModel)) {
        OnboardingScreen(
            termsOk = termsOk,
            onTermsOk = {
                termsOk = true
                prefs.edit().putBoolean("terms_ok", true).apply()
            },
            modelReady = modelReady,
            a11yOn = a11yOn,
            overlayGranted = overlayGranted,
            screenOn = allowRead && allowType && allowTouch && allowOcr,
            onScreenSwitch = { on ->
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
            },
            canAiHelp = modelReady && a11yOn && overlayGranted && allowRead && allowTouch,
            aiRunning = aiRunning,
            onOpenModel = { showModel = true },
            onAiHelp = {
                runAi(OnboardingWizard.GOAL)
            },
            onTry = { t ->
                showOnboarding = false
                prefs.edit().putBoolean("onboarded", true).apply()
                runAi(t)
            },
            onFinish = {
                showOnboarding = false
                prefs.edit().putBoolean("onboarded", true).apply()
            },
            onUseWeb = { aiSource = "web"; prefs.edit().putString("ai_source", "web").apply() }
        )
        return
    }
    var companionOn by remember { mutableStateOf(prefs.getBoolean("companion_on", false)) }
    if (!companionOn && tab == 2) tab = 0
    Scaffold(
        containerColor = Color.Transparent,
        bottomBar = {
            // 按用户要做的事组织：行动（下达、看进度）· 对话 · 记录（做过什么、撤回、终端）· 我的
            Column(Modifier.background(Color(LocalSkin.current.card)).navigationBarsPadding()) {
                SkinLine()
                if (aiRunning && tab in listOf(0, 5)) StopBar { runner.cancel() }
                Row(Modifier.fillMaxWidth().height(64.dp)) {
                    for ((label, idx) in listOf("行动" to 0, "对话" to 6, "记录" to 8, "我的" to 3)) {
                        val on = tab == idx || (idx == 0 && tab !in listOf(1, 2, 3, 4, 6, 7, 8, 9)) || (idx == 8 && tab in listOf(1, 7)) || (idx == 3 && tab in listOf(2, 4, 9))
                        val tint = Color(LocalSkin.current.let { if (on) it.primary else it.muted })
                        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides tint) {
                            Column(Modifier.weight(1f).fillMaxHeight().selectable(on, role = androidx.compose.ui.semantics.Role.Tab) { tab = idx },
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                                NavIcon(null, label, idx)
                                Text(label, style = if (on) Type.small.copy(fontWeight = FontWeight.SemiBold) else Type.small)
                            }
                        }
                    }
                }
            }
        }
    ) { inner ->
        // 换页：旧页面先轻轻淡下去、往下沉一点；看不见的时候再换成新页面（新页面排版最费劲的那一下藏在这里），
        // 等它排好了，再从下面浮上来、慢慢显出。动画时只改透明度和位置，不重新排版，所以顺。
        val pageScroll = rememberScrollState()
        val pageIn = remember { androidx.compose.animation.core.Animatable(1f) }
        var shownTab by remember { mutableStateOf(tab) }
        androidx.compose.runtime.LaunchedEffect(tab) {
            if (tab == shownTab) { pageIn.animateTo(1f, androidx.compose.animation.core.tween(200)); return@LaunchedEffect }
            pageIn.animateTo(0f, androidx.compose.animation.core.tween(80, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
            shownTab = tab
            pageScroll.scrollTo(0)
            androidx.compose.runtime.withFrameNanos { }
            pageIn.animateTo(1f, androidx.compose.animation.core.tween(180, easing = androidx.compose.animation.core.CubicBezierEasing(0.2f, 0f, 0f, 1f)))
        }
        // 1.9.34：键盘只由这里统一让位（清单里固定 adjustNothing，系统不推不缩）。
        // consumeWindowInsets(inner) 让 imePadding 自动扣掉底部导航栏已经留的那截，不会顶高
        if (shownTab == 6 || shownTab == 7 || shownTab == 11) Box(Modifier.padding(inner).consumeWindowInsets(inner).imePadding().graphicsLayer { val v = pageIn.value; alpha = v; translationY = (1f - v) * 14.dp.toPx() }) {
            // 1.9.196：对话页先显示智能体列表，点一个进入私聊
            if (shownTab == 6 && groupOpen != null) GroupChatPage(groupOpen!!) { groupOpen = null }
            else if (shownTab == 6 && !chatOpen) ChatListPage(busy = aiRunning, onOpen = { id ->
                val fa = context.applicationContext as FdsApp
                if (id == Characters.activeId(prefs) || Characters.switch(fa, id)) chatOpen = true
                else done(context, "另一个智能体正在执行任务，做完或停止后再打开这个")
            }, onOpenGroup = { gid -> groupOpen = gid })
            else if (shownTab == 6) ChatPage(aiRunning, lastTask, aiAnswer, modelReady,
                onSend = { t -> runAi(t) }, onStop = { runner.cancel() }, onOpenWork = { tab = 0 },
                navSpace = inner.calculateBottomPadding(), onBack = { chatOpen = false })
            else if (shownTab == 11) FocusBenchPage(aiRunning, lastTask, aiAnswer,
                onRun = { t, p -> if (p.isNotEmpty()) runner.relayTo = p; runAi(t) },
                onStop = { runner.cancel() }, onBack = { tab = 0 })
            else TerminalScreen(running = { runner.running }, embedded = true) { up() }
        } else Column(
            modifier = Modifier
                .padding(inner)
                .consumeWindowInsets(inner)
                .imePadding()
                .graphicsLayer {
                    val v = pageIn.value
                    alpha = v
                    translationY = (1f - v) * 14.dp.toPx()
                    val sc = 0.985f + 0.015f * v
                    scaleX = sc
                    scaleY = sc
                }
                .padding(horizontal = 20.dp)
                .verticalScroll(pageScroll),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Spacer(Modifier.height(0.dp))
            when (shownTab) {
                0 -> {
                    SkinHead("行动") {
                        Row(Modifier.widthIn(max = 220.dp).heightIn(min = 44.dp).clip(RoundedCornerShape(22.dp)).background(Color(LocalSkin.current.selected))
                            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "切换模型") { showModel = true }.padding(start = 16.dp, end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(remember(refreshTick, showModel, aiSource, providerId, modelName) { currentAiLabel(context, core) },
                                Modifier.weight(1f, fill = false), style = Type.small, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            GlyphIcon(Glyph.down, size = 16)
                        }
                    }
                    CrashNotice()
                    A11yFixCard(refreshTick)
                    if (!aiRunning) {
                        ActGreeting(activityLog, refreshTick)
                        ChatOnlyNotice(refreshTick)
                        ActInput(goal, modelReady, { goal = it }, actFiles, { tab = 11 }, { showModel = true }) { if (runAi(actFiles.with(goal))) { goal = ""; actFiles.files = emptyList(); prefs.edit().remove("act_draft").apply() } }
                    }
                    val unfinished = remember(refreshTick, aiRunning, shownTab) { if (aiRunning || runner.running) null else app.fds.Checkpoint.load(prefs) }
                    unfinished?.let { u ->
                        var gone by remember(u) { mutableStateOf(false) }
                        if (!gone) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { Text("未完成的任务", style = Type.bodyStrong); SkinCard {
                            Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(u.goal.take(80), style = Type.bodyStrong)
                                Text(
                                    "做到第 ${u.count} 步 · " + (if (u.paused) "暂停中" else "被中断了") + (if (u.by.isNotBlank()) " · 上次用的：" + u.by else ""),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                val risky = app.fds.Checkpoint.sideEffects(u)
                                if (risky.isNotEmpty()) Text("已做过的有副作用的步骤：" + risky.size + " 个，继续时不会重复", style = MaterialTheme.typography.bodySmall)
                                if (u.pending.isNotBlank()) Text("中断时正在执行：" + u.pending + "。不确定是否完成，继续时会先检查，不直接重做。", style = MaterialTheme.typography.bodySmall)
                                val confirm = rememberConfirm()
                                var undoMsg by remember(u) { mutableStateOf("") }
                                var undoTick by remember(u) { mutableStateOf(0) }
                                val undoIds = remember(u, undoTick) { UndoLog.taskEntries(context).map { it.id }.toSet() }
                                val undoN = undoIds.size
                                fun resumeTask(id: String? = null, name: String? = null) {
                                    if (app.fds.Checkpoint.load(prefs) != u) {
                                        undoMsg = "任务状态已变化，请重新打开行动页"
                                        return
                                    }
                                    gone = runAi(app.fds.Checkpoint.resumePrompt(u, name), id)
                                    if (!gone) undoMsg = "未能启动，已保留进度，请稍后重试"
                                }
                                if (undoMsg.isNotEmpty()) Text(undoMsg, style = MaterialTheme.typography.bodySmall)
                                Row(Modifier.padding(top = 6.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    SmallAction("继续") { resumeTask() }
                                    var relayMenu by remember { mutableStateOf(false) }
                                    Box {
                                        SmallAction("换个 AI") { relayMenu = true }
                                        DropdownMenu(expanded = relayMenu, onDismissRequest = { relayMenu = false }) {
                                            // 只列出能用的：填过 Key 的云端服务，和已选好的本地模型
                                            val targets = Providers.ALL.filter { it.id != Providers.CUSTOM && core.keyVault.hasKey(Providers.slot(it.id)) }
                                                .map { it.id to it.name } +
                                                (if (app.fds.local.LocalModels.selectedFile(context) != null) listOf("local" to "本地模型") else emptyList())
                                            if (targets.isEmpty()) DropdownMenuItem(text = { Text("还没有可用的 AI，请先在“模型”页设置") }, onClick = { relayMenu = false })
                                            for ((id, name) in targets) {
                                                DropdownMenuItem(text = { Text(name + if (name == u.by) "（上次用的）" else "") }, onClick = {
                                                    relayMenu = false
                                                    resumeTask(id, name)
                                                })
                                            }
                                        }
                                    }
                                    SmallAction("放弃") {
                                        confirm.ask("放弃上次任务？", "将清除恢复进度，保留已完成的文件改动。") {
                                            if (!runner.running && app.fds.Checkpoint.load(prefs) == u) {
                                                app.fds.Checkpoint.clear(prefs)
                                                gone = true
                                            } else undoMsg = "任务状态已变化，请重新打开行动页"
                                        }
                                    }
                                    if (undoN > 0) SmallAction("放弃并撤回改动（" + undoN + " 处）") {
                                        confirm.ask("撤回并放弃任务？", "将恢复旧内容或删除新建文件，共 $undoN 处。全部撤回后才清除恢复进度。") {
                                            if (runner.running || app.fds.Checkpoint.load(prefs) != u) {
                                                undoMsg = "任务状态已变化，请重新打开行动页"
                                            } else {
                                                val result = UndoLog.rollback(context, undoIds)
                                                undoMsg = result.message
                                                undoTick++
                                                if (result.complete && !runner.running && app.fds.Checkpoint.load(prefs) == u) {
                                                    app.fds.Checkpoint.clear(prefs)
                                                    gone = true
                                                    android.widget.Toast.makeText(context, undoMsg, android.widget.Toast.LENGTH_LONG).show()
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } }
                    }
        // ---- 还需要的系统权限（只列出你开的功能用得上、但还没给的） ----
        val needA11y = (allowRead || allowType || allowTouch || allowOcr) && !a11yOn
        val needOverlay = (ballOn || allowTouch || aiSource == "web") && !overlayGranted
        val needWrite = allowSettings && !writeSettingsOk
        val needDnd = allowSettings && !dndOk
        val needNotif = allowNotif && !notifOk
        if (needA11y || needOverlay || needWrite || needDnd || needNotif) {
            val count = listOf(needA11y, needOverlay, needWrite, needDnd, needNotif).count { it }
            fun open(i: Intent) = context.startActivity(i)
            val pkg = Uri.parse("package:" + context.packageName)
            SkinCard {
                SkinLink("$count 项能力需要系统权限", value = if (showPerms) "收起" else "去开启", first = true, arrow = !showPerms, waiting = true) { showPerms = !showPerms }
                if (showPerms) {
                    if (needA11y) SkinLink("无障碍服务", "读屏与点击") { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    if (needOverlay) SkinLink("悬浮窗", "显示授权弹窗、网页版 AI 和悬浮球") { open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg)) }
                    if (needWrite) SkinLink("修改系统设置", "调节亮度") { open(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkg)) }
                    if (needDnd) SkinLink("勿扰权限", "开关勿扰模式") { open(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
                    if (needNotif) SkinLink("通知使用权", "读取通知") { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
                    SkinLine()
                    Text("开启后回到 FDS，这里会自动刷新。刚更新过版本而截图识别不可用时，请把无障碍服务关闭后重新打开。", Modifier.padding(16.dp), style = Type.small, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

                    // 设备与安全状态放在最近任务之后，避免重复显示顶部的模型。
                    // 还没接 AI：放一个一步步的接入引导（接好就自动消失）
                    if (!modelReady && aiSource != "local") AiSetupCard(core, startOpen = false) { id ->
                        providerId = id
                        hasKey = true
                        aiSource = "cloud"
                        val pv = Providers.byId(id)
                        modelName = prefs.getString(if (pv.id == "deepseek") "model" else "model_" + pv.id, pv.defaultModel) ?: pv.defaultModel
                    }
                    if (!modelReady && aiSource != "local") WebStartCard { aiSource = "web" }

                    // 任务状态：只在正在做、或刚做完时出现（以前的“执行中心”和“最近任务”合成一张）
                    var answerY by remember { mutableStateOf(-1) }
                    // 做完了、而你已经往下翻过了：轻轻滚回到回答
                    androidx.compose.runtime.LaunchedEffect(aiAnswer, aiRunning) {
                        if (!aiRunning && aiAnswer.isNotEmpty() && answerY >= 0 && pageScroll.value > answerY) pageScroll.animateScrollTo(answerY)
                    }
                    if (aiRunning) {
                        ActRunning(lastTask, remember { core.registry.descriptors().associate { it.id to it.name } },
                            if (lastTask.contains("【专注台】")) ({ tab = 11 }) else null, { tab = 5 }, { visit(7) })
                    } else if (lastTask.isNotEmpty()) Box(Modifier.onGloballyPositioned { answerY = it.positionInParent().y.toInt() }) { FdsCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("最近一次任务", Modifier.weight(1f), style = Type.bodyStrong)
                            // 1.9.48：终端在底栏已经有了，这里只留「详情」
                            TextButton(onClick = { tab = 5 }) { Text("详情") }
                        }
                        if (lastTask.isNotEmpty()) Text("你：" + ChatView.userText(lastTask).take(80), style = Type.small, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (aiAnswer.isNotEmpty()) {
                            ThoughtTimeline(done = true)
                            if (lastTask.contains("【专注台】")) BenchPreview(aiRunning)
                            Reveal(aiAnswer) {
                                androidx.compose.foundation.text.selection.SelectionContainer { Column { AnswerText(aiAnswer) } }
                                TaskOutputsList(aiAnswer)
                                FailureNotice(aiAnswer, { showModel = true }, { runAi(lastTask) }, lastTask, { t -> runAi(t) })
                                val st = remember(aiAnswer) { AiTerminal.stats() }
                                val done = doneLine(st.first, st.second, st.third)
                                val usageLine = Usage.taskLine()
                                val foot = listOf(done, usageLine).filter { it.isNotEmpty() }.joinToString("\n")
                                if (foot.isNotEmpty()) Text(foot, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    } }

                    if (!aiRunning) UpgradeHintCard(Principals.localId(Characters.activeId(prefs)), block = false)

                    // 进行中的长期项目：工作台上直接“接着做”，不用先钻进项目页
                    val activeProject = remember(refreshTick, aiRunning, showProjects) {
                        try { Projects.active(Projects.list(context)) } catch (e: Exception) { null }
                    }
                    if (activeProject != null && !aiRunning) FdsCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(Projects.kind(activeProject.kind).mark + "  《" + activeProject.title + "》", style = MaterialTheme.typography.titleSmall)
                                Text(if (activeProject.next.isNotBlank()) "下一步：" + activeProject.next.take(40)
                                    else activeProject.steps.count { it.status == "done" }.toString() + "/" + activeProject.steps.size + " 步",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                            TextButton(enabled = modelReady, onClick = { runAi(Projects.continuePrompt(activeProject)) }) { Text("接着做") }
                        }
                    }
                    if (!aiRunning) {
                        RecentTaskSection(activityLog, aiRunning, limit = 3, onOpenAll = { openLog() },
                            onOpenTask = { start, title -> openLog(start, title) })
                        TodayStatus(aiRunning, onUndo = { showUndo = true }, onRelay = { conn = "relay" })
                    }
                    WorkflowRunHost()
                    // 1.9.97：「更多」拆掉了——行动页只管下达和看进度；项目、输入筐在「记录」，AI、构建、权限在「我的」
                }

                8 -> {
                    RecordsPage(activityLog, aiRunning,
                        onOpenLog = { openLog() },
                        onOpenTerminal = { visit(7) },
                        onOpenJournal = { showJournal = true },
                        onOpenProjects = { showProjects = true },
                        onOpenInbox = { visit(1) },
                        onOpenTask = { start, title -> openLog(start, title) })
                }

                1 -> {
                    PageHeader("收集箱与规范卡", "给 AI 的文件，和 AI 写代码前要读的规范卡", "curious")
                    TextButton(onClick = { up() }) { Text("‹ 返回") }
                    InboxScreen(busy = aiRunning) { t -> if (runAi(t)) tab = 0 }
                }

                // 1.9.193：陪伴页去掉了

                5 -> {
                    TaskPage(aiRunning, lastTask, aiAnswer, log, core, runner,
                        onOpenModel = { showModel = true }, onRun = { t -> runAi(t) },
                        onShowLog = { openLog() }, onShowJournal = { showJournal = true })
                }

                4 -> {
                    ToolboxPage(refreshTick, overlayGranted, personalTick, { up() },
                        onShowFiles = { showFiles = true },
                        onAskPersonal = { personalLauncher.launch(arrayOf(android.Manifest.permission.READ_CONTACTS, android.Manifest.permission.READ_CALENDAR)) },
                        onRun = { t -> runAi(t) },
                        onPermsChanged = { applyTier("") })
                }

                else -> {
                    SettingsPage(a11yOn, overlayGranted, refreshTick, ballOn, voiceOn,
                        allMode = tab == 9, place = settingsSub, onBack = { tab = 3 },
                        memoryCount = { runner.memoryCount() },
                        onOpen = { w -> when (w) { "allsettings" -> { settingsSub.value = ""; tab = 9 }; "bench" -> showBench = true; "companion" -> tab = 2; "toolbox" -> visit(4); "shizuku" -> showShizuku = true;
                            "webtools" -> showWebTools = true; "team", "relay", "wf", "env", "gh", "starter", "dev" -> conn = w;
                            "demo" -> conn = "demo"
                            "memory" -> showMemory = true; "account" -> showAccount = true; "onboarding" -> showOnboarding = true;
                            "about" -> showAbout = true; "notes" -> showAllNotes = true; "model" -> showModel = true; "log" -> openLog() } },
                        onClearMemory = { runner.clearAllMemory(); lastTask = ""; aiAnswer = "" },
                        onCompanion = { companionOn = it }, onBall = { setBall(it) },
                        onVoice = { on -> if (on) micLauncher.launch(Manifest.permission.RECORD_AUDIO) else { voiceOn = false; prefs.edit().putBoolean("voice", false).apply() } })
                }
            }
            // 点哪行，就在屏幕中间弹出那一项；点外面收起（哪一页都能弹）
            PopPanel(visible = showBench, onDismiss = { showBench = false }) { BenchPanel() }
            PopPanel(visible = showUndo, onDismiss = { showUndo = false }) { UndoPanel() }
            PopPanel(visible = conn in listOf("team", "gh", "relay", "own", "wf", "env", "dev", "demo"), onDismiss = { conn = "" }) {
                when (conn) {
                    "demo" -> DemoPanel(onRunAi = {
                        try { DemoTry.prepare(context); conn = ""; tab = 0; runAi(DemoTry.TASK) } catch (e: Throwable) {
                            android.widget.Toast.makeText(context, "准备示例文件失败：" + (e.message ?: ""), android.widget.Toast.LENGTH_LONG).show() }
                    })
                    "team" -> app.fds.team.TeamCard(core) { conn = ""; showModel = true }
                    "gh" -> GitHubCard(startOpen = true)
                    "relay" -> app.fds.relay.RelayCard()
                    "own" -> OwnAccountsPanel()
                    "env" -> { DevModeRow(); ExtPacksPanel(); BridgeDiagnosticsCard() }
                    "dev" -> DevModeRow()
                    "wf" -> WorkflowCard(onRun = { t -> conn = ""; tab = 0; runAi(t) })
                }
            }
            if (conn == "starter") StarterCard(openNow = true) { conn = "" }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
internal fun FdsCard(content: @Composable ColumnScope.() -> Unit) = SkinCard {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
internal fun SectionTitle(title: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (action != null) {
            Text(
                "$action >",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { onAction() }.padding(4.dp)
            )
        }
    }
}
