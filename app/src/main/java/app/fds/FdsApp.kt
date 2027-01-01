package app.fds

import android.app.Application
import android.content.Context
import java.io.File

/** One FdsCore and one AgentRunner for the whole process, shared by the screen and the floating ball. */
class FdsApp : Application() {
    val core by lazy { FdsCore(this) }

    override fun onCreate() {
        super.onCreate()
        // Python 沙箱跑在单独的进程里，那个进程不需要 FDS 的任何启动工作
        if (Application.getProcessName() != packageName) return
        registerActivityLifecycleCallbacks(OwnScreens)
        val prefs = getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        prefs.edit().remove(app.fds.relay.DevTask.ENABLE).remove("touch_shield").apply()
        CageAccess.switchOver(this)   // 旧开关换算成各智能体自己的设置，先于任何任务入口
        SharedState.load()   // 要在下面开始的各个后台线程之前
        app.fds.modules.ModuleHost.init(this)
        app.fds.launcher.BuiltInShell.init(this)
        Thread { app.fds.relay.LinkKeeper.note(this) }.start()
        StatusBook.watch(this)
        // 配对更新：先同步恢复升级闸门（先于任何任务入口），再在后台核实上次安装；核实前闸门保持关闭
        app.fds.update.UpgradeGate.init(this)
        if (BuildConfig.FDS_WORKER_PRODUCTION) Thread {
            try { app.fds.update.PairUpdater.reconcile(this) } catch (e: Throwable) { android.util.Log.e("FDS-PairUpdate", "reconcile at start failed", e) }
        }.start()
        // If the app ever dies from an error, write the reason into the log so it can be read after restarting.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                log.add("【异常退出】" + error.javaClass.name + ": " + (error.message ?: "") + " @ " +
                    (error.stackTrace.take(4).joinToString(" | ")))
            } catch (e: Throwable) {
                // nothing more can be done
            }
            // 下次打开时在工作台提示，并能一键复制发给开发者
            try {
                getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit()
                    .putString("last_crash", CrashText.of(error, try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (x: Throwable) { "" }))
                    .putString("crash_brief", CrashText.brief(error))
                    .putLong("last_crash_at", System.currentTimeMillis()).commit()
            } catch (e: Throwable) { }
            previous?.uncaughtException(thread, error)
        }
        try { app.fds.tools.screen.ScreenPrivacy.load(getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)) } catch (e: Throwable) { }
        // 1.9.141：终端日志写进手机本地（按天一个文件，保留 7 天），只存在这部手机上
        try {
            val dir = java.io.File(filesDir, "terminal").also { it.mkdirs() }
            dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 7L * 86_400_000 }?.forEach { it.delete() }
            val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            val clock = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            val io = java.util.concurrent.ThreadPoolExecutor(1, 1, 0L,
                java.util.concurrent.TimeUnit.MILLISECONDS, java.util.concurrent.ArrayBlockingQueue<Runnable>(512),
                java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy())
            AiTerminal.sink = { l ->
                io.execute {
                    try {
                        val f = java.io.File(dir, day.format(java.util.Date(l.time)) + ".log")
                        BoundedLogs.terminal(f, clock.format(java.util.Date(l.time)) + " " + (AiTerminal.TAGS[l.kind] ?: "") + " " + (if (l.who.isNotEmpty()) "[" + l.who + "] " else "") + l.text.replace("\n", "\n    ") + "\n")
                    } catch (e: Throwable) { }
                }
            }
        } catch (e: Throwable) { }
        try { GptChan.sync(getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)) } catch (e: Throwable) { }
        try { Sched.rescheduleAll(this) } catch (e: Throwable) { }
        try { Later.rearm(this) } catch (e: Throwable) { }
        try { Workspaces.activeAgent = Workspaces.agentOfCharacter(Characters.activeId(getSharedPreferences("fds_prefs", Context.MODE_PRIVATE))) } catch (e: Throwable) { }
        // 1.9.193：陪伴去掉了，顺手取消以前定下的「主动找你」闹钟、关掉开关
        try { getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().putBoolean("companion_on", false).apply() } catch (e: Throwable) { }
        // 更新时下载的旧安装包装完就没用了，每次启动在后台清掉（以前不会删，更新越多越占地方）
        Thread { StorageUsage.cleanOldApks(this); StorageUsage.purgeRecycle(this); try { UndoLog.cleanOrphans(this); UndoLog.enforceNow(this) } catch (e: Throwable) { } }.start()
        // 没下完的文件：上次被中断的接着下
        app.fds.net.Downloads.init(this)
        Thread { try { Thread.sleep(4_000); app.fds.net.Downloads.resume(this) } catch (e: Throwable) { } }.start()
        // 常驻的网页：手机重启、FDS 更新以后回到原来的地方
        Thread { try { Thread.sleep(6_000); app.fds.browse.Browser.restore(this) } catch (e: Throwable) { } }.start()
        // 读屏服务“出现故障”（系统开关开着、服务却停了）时：先试着自己修，修不了发个通知告诉用户怎么修
        Thread {
            try { Thread.sleep(10_000); app.fds.tools.screen.A11yHealth.checkInBackground(this) } catch (e: Throwable) { }
        }.start()
    }
    val log by lazy { ActivityLog(File(filesDir, "fds-log.txt")) }
    val conversation by lazy {
        ConversationStore(Characters.chatFile(filesDir, Characters.activeId(getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)))).also { c ->
            c.onEvict = { t -> core.episodes.archiveTurn(t.task, t.answer, t.timeMs, t.tags) }
        }
    }
    val approver by lazy { OverlayApproval(this) }
    val runner by lazy {
        AgentRunner(core, getSharedPreferences("fds_prefs", Context.MODE_PRIVATE), approver, log, conversation)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        try { app.fds.webai.WebAiManager.onTrimMemory(level) } catch (e: Throwable) { }
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) MemoryLook.left(this)
    }
}
