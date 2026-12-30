package app.fds.net

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/** 只负责让系统知道 FDS 正在下载、显示进度通知；下载本身在 [Downloads] 里。系统不让开时照样下，只是更容易被中断。 */
class DownloadService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        starting = false; Downloads.init(this)
        if (intent?.action == PAUSE) Downloads.active.forEach { Downloads.pause(it.id) }
        try { startForeground(NOTE, note(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC); live = this } catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
        if (Downloads.active.isEmpty()) close()
        return START_NOT_STICKY
    }
    private fun close() { live = null; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
    override fun onDestroy() { if (live === this) live = null; super.onDestroy() }

    /** 安卓 15 起，后台下载一天累计有上限。到了必须马上停，下好的都留着。 */
    override fun onTimeout(startId: Int, fgsType: Int) { Downloads.hold(); close()
        manager(this).notify(DONE, base(this, "下载已暂停，已下载的内容已保留", "今日后台下载时长已达系统上限。点击打开 FDS 后自动续传").setAutoCancel(true).build()) }

    companion object {
        private const val CHANNEL = "fds_download"; private const val NOTE = 4715; private const val DONE = 4716; private const val PAUSE = "app.fds.DOWNLOAD_PAUSE"
        @Volatile private var live: DownloadService? = null
        private val main = Handler(Looper.getMainLooper())
        private fun manager(c: Context) = c.getSystemService(NotificationManager::class.java).also { it.createNotificationChannel(NotificationChannel(CHANNEL, "文件下载", NotificationManager.IMPORTANCE_LOW)) }

        private fun base(c: Context, title: String, text: String): Notification.Builder { manager(c)
            val open = c.packageManager.getLaunchIntentForPackage(c.packageName)?.let { PendingIntent.getActivity(c, 0, it, PendingIntent.FLAG_IMMUTABLE) }
            return Notification.Builder(c, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(title).setContentText(text).setContentIntent(open).setOnlyAlertOnce(true) }

        private fun note(c: Context): Notification { val l = Downloads.active; val i = l.firstOrNull(); val total = l.sumOf { it.total }; val known = l.isNotEmpty() && l.all { it.total > 0 }; val pct = if (known) (l.sumOf { it.done } * 100 / total).toInt().coerceIn(0, 100) else 0
            return base(c, if (l.size > 1) l.count { !Downloads.waiting(it) }.let { n -> "正在下载 $n 个文件" + if (n < l.size) "，${l.size - n} 个排队中" else "" } else "正在下载 " + i?.title.orEmpty(), (if (known) "$pct%" else "下载中") + i?.note.orEmpty().let { if (it.isEmpty()) "" else " · $it" }).setOngoing(true).setProgress(100, pct, !known)
                .addAction(Notification.Action.Builder(null, "暂停", PendingIntent.getService(c, 1, Intent(c, DownloadService::class.java).setAction(PAUSE), PendingIntent.FLAG_IMMUTABLE)).build()).build() }

        /** 已经请求启动、系统还没送到。这时不能再请求，也不能停，否则系统会直接结束应用。只在主线程上读写。 */
        private var starting = false
        internal fun show(c: Context) { main.post { if (live == null && !starting && Downloads.active.isNotEmpty()) try { c.startForegroundService(Intent(c, DownloadService::class.java)); starting = true } catch (_: Exception) { } } }
        internal fun refresh(c: Context) = main.post { val s = live ?: return@post; if (Downloads.active.isEmpty()) { if (!starting) s.close() } else manager(c).notify(NOTE, note(c)) }
        internal fun finished(c: Context, i: Downloads.Item) { try { manager(c).notify(i.id, DONE, base(c, i.title + " 下载完成", when (i.kind) { Downloads.Kind.PHONE -> "已保存至「下载/FDS」，文件名：${i.saved}"; Downloads.Kind.MODEL -> "请返回 FDS 的「模型」页选用"; Downloads.Kind.KEEP -> "请返回 FDS 安装" })
            .setSmallIcon(android.R.drawable.stat_sys_download_done).setAutoCancel(true).build()) } catch (_: Exception) { } }
    }
}
