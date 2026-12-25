package app.fds.browse

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/** 有常驻的网页时托着 FDS，不让系统在后台把它关掉。只有用户点了「常驻」才会有，通知里随时能全部关掉。 */
class BrowserService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        now = this; val n = first ?: try { Browser.notice() } catch (_: Exception) { null }
        if (n == null) { stopSelf(); return START_NOT_STICKY }
        front(n); if (Browser.list().none { it.keep }) { stop(); Browser.note() }; return START_NOT_STICKY
    }
    private fun front(n: Notification) = if (Build.VERSION.SDK_INT >= 34) startForeground(Browser.NOTE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(Browser.NOTE, n)
    override fun onDestroy() { now = null; super.onDestroy() }

    companion object {
        @Volatile private var now: BrowserService? = null
        @Volatile private var first: Notification? = null
        /** 返回 false = 系统现在不让启动，调用的地方照常发普通通知。 */
        internal fun show(c: Context, n: Notification): Boolean = try { first = n; now?.front(n) ?: c.startForegroundService(Intent(c, BrowserService::class.java)); true } catch (_: Exception) { false }
        internal fun stop() { now?.let { it.stopForeground(STOP_FOREGROUND_REMOVE); it.stopSelf() }; now = null }
    }
}
