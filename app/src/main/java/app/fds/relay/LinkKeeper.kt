package app.fds.relay

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.ApplicationExitInfo
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import app.fds.relay.pair.PairingHost
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 让外部连接在手机息屏休眠后还在。手机睡着时 CPU 停了，应用里的计时器跟着停：断线后「过几秒重连」可能几小时都等不到，心跳也不发。
 * 所以隔一段时间用系统闹钟叫醒一次，留几十秒把该做的做完，马上放手，不一直耗着电。
 */
internal object LinkKeeper {
    private const val MINUTE = 60_000L
    /** 连着的隔 15 分钟看一眼，断着的隔 5 分钟。系统深度休眠时自己会放慢到 9 分钟以上。 */
    fun gap(connected: Boolean): Long = if (connected) 15 * MINUTE else 5 * MINUTE

    private fun alarms(c: Context) = c.getSystemService(AlarmManager::class.java)
    private fun intent(c: Context) = PendingIntent.getBroadcast(c, 4722, Intent(c, LinkReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    /** 允许后台运行（不受省电限制）的应用可以定准点的闹钟；不准点的闹钟系统会一拖再拖，FDS 被关掉后可能一个多小时都没人叫醒。 */
    fun arm(c: Context, connected: Boolean) {
        val at = SystemClock.elapsedRealtime() + gap(connected)
        try { if (Build.VERSION.SDK_INT < 31 || alarms(c).canScheduleExactAlarms()) { alarms(c).setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent(c)); return } } catch (_: Exception) { }
        try { alarms(c).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent(c)) } catch (_: Exception) { }
    }
    fun disarm(c: Context) { try { alarms(c).cancel(intent(c)) } catch (_: Exception) { }; try { c.getSystemService(JobScheduler::class.java).cancel(JOB) } catch (_: Exception) { } }

    private const val JOB = 47111
    /** 第二条恢复途径：系统的定期后台任务，和闹钟互不依赖，重启手机后也还在。已经排上的不重排，否则每次都重新计时。 */
    fun guard(c: Context) { try {
        val s = c.getSystemService(JobScheduler::class.java)
        if (s.getPendingJob(JOB) == null) s.schedule(JobInfo.Builder(JOB, ComponentName(c, LinkJob::class.java)).setPeriodic(15 * MINUTE).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPersisted(true).build())
    } catch (_: Exception) { } }

    /** 做这件事期间不让手机睡着。最长 maxMs，到点系统自己收回。 */
    fun <T> awake(c: Context, maxMs: Long, block: () -> T): T { val lock = hold(c, maxMs); try { return block() } finally { free(lock) } }
    fun hold(c: Context, maxMs: Long): PowerManager.WakeLock? = try { c.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "fds:link").apply { setReferenceCounted(false); acquire(maxMs) } } catch (_: Exception) { null }
    fun free(lock: PowerManager.WakeLock?) { try { if (lock?.isHeld == true) lock.release() } catch (_: Exception) { } }

    /** 被闹钟叫醒：FDS 被系统关掉过就重新开始；断着就立刻连；连着就等一轮心跳，断了能当场发现。 */
    fun beat(c: Context, by: String = "系统闹钟") {
        if (!PairingHost.wanted(c)) { disarm(c); return }
        if (PairingHost.state == "未开启") try { (c.applicationContext as app.fds.FdsApp).log.add("【后台】FDS 曾停止运行，已由${by}自动恢复") } catch (_: Exception) { }
        arm(c, PairingHost.state == "已连接"); PairingHost.sync(c)
        val end = SystemClock.elapsedRealtime() + if (PairingHost.state == "已连接") 40_000 else 30_000; val was = PairingHost.state == "已连接"
        while (SystemClock.elapsedRealtime() < end && (was || PairingHost.state != "已连接")) Thread.sleep(500)
    }

    // ---- 省电限制 ----
    fun unlimited(c: Context) = try { c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName) } catch (_: Exception) { false }
    /** 打开系统自己的询问，由用户决定。 */
    fun ask(c: Context): Boolean {
        for (i in listOf(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + c.packageName)), Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)))
            try { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true } catch (_: Exception) { }
        return false
    }

    // ---- 上次是被什么结束的 ----
    fun why(reason: Int): String? = when (reason) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "内存不够，被系统关闭"
        ApplicationExitInfo.REASON_SIGNALED -> "被系统直接结束"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "用电或占用过多，被系统关闭"
        ApplicationExitInfo.REASON_USER_REQUESTED, ApplicationExitInfo.REASON_USER_STOPPED -> "被强制停止或清理后台"
        ApplicationExitInfo.REASON_ANR -> "未响应，被系统关闭"
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE -> "出错退出"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "权限改动后系统重启了它"
        ApplicationExitInfo.REASON_OTHER, ApplicationExitInfo.REASON_UNKNOWN -> "被系统关闭"
        else -> null   // 自己退出、更新等，不算意外
    }
    /** 系统留着的最近几次意外中断，新的在前。只看最后一条会漏：更新一次，前面被关掉的就看不到了。 */
    fun exits(c: Context): List<String> { val p = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        return merge(p.getString("exits", null).orEmpty(), system(c)).take(6).map { it.second } }
    private const val KEPT = 20
    /** 隔了多久重新运行。 */
    internal fun back(ms: Long): String = when { ms < 0 -> ""; ms < 120_000 -> "，${ms / 1000} 秒后恢复运行"; ms < 7_200_000 -> "，${ms / 60_000} 分钟后恢复运行"; else -> "，${ms / 3_600_000} 小时后恢复运行" }
    /** 系统只留最近 16 条，FDS 的其他进程退出也占名额，几次之后主进程的记录就被挤掉了；所以自己另存一份。每行：时刻、制表符、内容。新的在前。 */
    internal fun merge(saved: String, now: List<Pair<Long, String>>): List<Pair<Long, String>> =
        (saved.lines().mapNotNull { l -> l.substringBefore('\t').toLongOrNull()?.let { it to l.substringAfter('\t') } } + now).distinctBy { it.first }.sortedByDescending { it.first }.take(KEPT)
    /** 被结束时系统把它当成什么：同样是内存不足，前台服务和缓存进程被关掉的原因不一样。 */
    private fun level(n: Int) = "，当时级别 " + when (n) { 100 -> "前台"; 125 -> "前台服务"; 200 -> "可见"; 230 -> "可感知"; 300 -> "后台服务"; 400 -> "缓存"; else -> "" } + "（$n）"
    private fun system(c: Context): List<Pair<Long, String>> = try { c.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 0).filter { it.processName == c.packageName }
        .mapNotNull { e -> why(e.reason)?.let { e.timestamp to (SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(e.timestamp)) + " " + it + "（${e.reason}/${e.status}" + e.description.orEmpty().replace(Regex("\\s+"), " ").take(80).let { d -> if (d.isEmpty()) "" else " $d" } + "）" + level(e.importance) + app.fds.MemoryLook.atExit(e.pss, e.rss)) } } } catch (_: Exception) { emptyList() }
    /** FDS 启动时记一次，写进日志；同一次不重复写。 */
    fun note(c: Context) { try {
        val p = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE); val seen = p.getLong("last_exit_at", 0L)
        val e = c.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 0).firstOrNull { it.processName == c.packageName }
        // 紧接着这次启动的那一条，才知道隔了多久恢复
        val born = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime())
        val all = merge(p.getString("exits", null).orEmpty(), system(c).map { if (it.first == e?.timestamp && it.first > seen) it.first to it.second + back(born - it.first) else it })
        p.edit().putString("exits", all.joinToString("\n") { "${it.first}\t${it.second}" }).apply()
        for (x in all.filter { it.first > seen }.reversed()) (c.applicationContext as app.fds.FdsApp).log.add("【后台】FDS 在 " + x.second)
        if (e == null || e.timestamp <= seen) return
        p.edit().putLong("last_exit_at", e.timestamp).putString("last_exit", why(e.reason)?.let { "FDS 在 " + SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(e.timestamp)) + " " + it }.orEmpty()).apply()
    } catch (_: Exception) { } }
    fun last(c: Context): String = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getString("last_exit", null).orEmpty()
}

/** 见 [LinkKeeper.guard]。连着就什么都不做。 */
class LinkJob : JobService() {
    override fun onStartJob(p: JobParameters): Boolean {
        val c = applicationContext
        if (PairingHost.shown == "已连接") return false
        Thread { try { LinkKeeper.beat(c, "后台任务") } catch (_: Exception) { } finally { jobFinished(p, false) } }.start()
        return true
    }
    override fun onStopJob(p: JobParameters) = false
}

/** 高级权限服务发现 FDS 被系统关掉后发来的，见 [app.fds.launcher.ShellMain]。清单里限定只有系统 shell 能发；这里只做和闹钟一样的事，不读内容。 */
class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) { count++
        val c = context.applicationContext; val done = goAsync(); val lock = LinkKeeper.hold(c, 60_000)
        val work = Thread { try { LinkKeeper.beat(c, "高级权限服务") } catch (_: Exception) { } finally { LinkKeeper.free(lock) } }.apply { start() }
        Thread { try { work.join(8_000); done.finish() } catch (_: Exception) { } }.start()
    }
    companion object { @Volatile internal var count = 0 }
}

/** 只收自己定的闹钟。 */
class LinkReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val c = context.applicationContext; val done = goAsync()
        // 系统只保证到这个函数返回之前不睡，所以先在这里拿住，再交给线程；广播本身最多留 10 秒
        val lock = LinkKeeper.hold(c, 60_000)
        val work = Thread { try { LinkKeeper.beat(c) } catch (_: Exception) { } finally { LinkKeeper.free(lock) } }.apply { start() }
        Thread { try { work.join(8_000); done.finish() } catch (_: Exception) { } }.start()
    }
}
