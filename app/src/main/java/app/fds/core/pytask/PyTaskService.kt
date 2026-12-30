package app.fds.core.pytask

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

/** 只负责让系统知道有 Python 任务在运行，并显示进度通知；任务本身在 [PyTasks] 里。系统不允许启动时任务照常运行，只是更容易被中断。 */
class PyTaskService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        starting = false; PyTasks.store(this)
        if (intent?.action == STOP) PyTasks.stopAll(this)
        if (intent?.action == STOP_ONE) intent.getStringExtra("id")?.let { PyTasks.stop(this, it) }
        try { startForeground(NOTE, note(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE); live = this } catch (_: Exception) { stopSelf(); return START_NOT_STICKY }
        if (PyTasks.active.isEmpty()) close()
        return START_NOT_STICKY
    }
    private fun close() { live = null; stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
    override fun onDestroy() { if (live === this) live = null; super.onDestroy() }

    companion object {
        private const val CHANNEL = "fds_python"; private const val NOTE = 4717; private const val STOP = "app.fds.PYTHON_STOP"; private const val STOP_ONE = "app.fds.PYTHON_STOP_ONE"
        @Volatile private var live: PyTaskService? = null
        /** 后台保护是否生效。 */
        val protectedNow get() = live != null
        private val main = Handler(Looper.getMainLooper())
        private fun manager(c: Context) = c.getSystemService(NotificationManager::class.java).also { it.createNotificationChannel(NotificationChannel(CHANNEL, "Python 任务", NotificationManager.IMPORTANCE_LOW)) }

        private fun note(c: Context): Notification { val m = manager(c); val l = PyTasks.active; val t = l.firstOrNull { it.state != PyState.QUEUED } ?: l.lastOrNull(); val total = t?.total
            val pct = if (t != null && total != null) (t.done * 100 / total).toInt().coerceIn(0, 100) else 0; m.areNotificationsEnabled()
            val open = c.packageManager.getLaunchIntentForPackage(c.packageName)?.let { PendingIntent.getActivity(c, 0, it, PendingIntent.FLAG_IMMUTABLE) }
            return Notification.Builder(c, CHANNEL).setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle("Python 任务：" + t?.title.orEmpty())
                .setContentText(listOfNotNull(t?.state?.label, t?.stage?.ifEmpty { null }, if (total != null) "$pct%" else null, if (l.size > 1) "共 ${l.size} 个任务" else null).joinToString(" · "))
                .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true).setProgress(100, pct, total == null)
                .apply {
                    fun act(label: String, code: Int, i: Intent) { addAction(Notification.Action.Builder(null, label, PendingIntent.getService(c, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()) }
                    if (t != null) act(if (l.size > 1) "停止当前任务" else "停止", 3, Intent(c, PyTaskService::class.java).setAction(STOP_ONE).putExtra("id", t.id))
                    if (l.size > 1) act("全部停止（${l.size}）", 2, Intent(c, PyTaskService::class.java).setAction(STOP))
                }.build() }

        /** 已经请求启动、系统还没送到。这时不能再请求，也不能停：停在它前面，系统会当成没有按时显示通知，直接结束应用。只在主线程上读写。 */
        private var starting = false
        internal fun show(c: Context) = main.post { if (live == null && !starting && PyTasks.active.isNotEmpty()) try { c.startForegroundService(Intent(c, PyTaskService::class.java)); starting = true } catch (_: Exception) { } }
        internal fun refresh(c: Context) = main.post { val s = live ?: return@post; if (PyTasks.active.isEmpty()) { if (!starting) s.close() } else manager(c).notify(NOTE, note(c)) }
    }
}
