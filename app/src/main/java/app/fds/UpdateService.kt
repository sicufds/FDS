package app.fds

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 更新下载服务：自己在后台下载，不依赖系统的下载管理器（有些系统会让它一直排队）。
 * 通知栏显示进度；断网会自动重试并从断点接着下；切页面、退出 App 都不影响。
 */
class UpdateService : Service() {
    companion object {
        @Volatile var running = false
        @Volatile var done = 0L
        @Volatile var total = 0L
        @Volatile var message = ""
        /** 正在下的是哪个版本。 */
        @Volatile var version = ""
        @Volatile private var connection: HttpURLConnection? = null
        /** 系统说后台下载的时间用完了。 */
        @Volatile private var overtime = false
        private const val CHANNEL = "fds_update"
        private const val NOTE_ID = 4711

        fun start(c: Context) {
            ContextCompat.startForegroundService(c, Intent(c, UpdateService::class.java))
        }

        /** 断开当前连接，让下载线程马上发现自己已被取消或换了版本。 */
        fun interrupt() {
            val old = connection ?: return
            Thread { try { old.disconnect() } catch (_: Exception) { } }.start()
        }
    }

    private class Cancelled : IOException("已取消")

    /** 用户取消了，或改成下载别的版本。 */
    private fun dropped(p: android.content.SharedPreferences, ver: String) = p.getString("update_dl_ver", null) != ver
    /** 用户按了暂停：停下，但下好的部分留着。 */
    private fun paused(p: android.content.SharedPreferences) = p.getBoolean("update_dl_paused", false)
    private fun halt(p: android.content.SharedPreferences, ver: String) = dropped(p, ver) || overtime || paused(p)

    override fun onBind(intent: Intent?): IBinder? = null

    private fun builder(title: String, text: String): Notification.Builder {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        val pi = if (launch != null) PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE) else null
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pi)
            .setOnlyAlertOnce(true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val p = getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val ver = p.getString("update_dl_ver", null)
        val url = p.getString("update_dl_url", null)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "FDS 更新下载", NotificationManager.IMPORTANCE_LOW))
        try {
            startForeground(
                NOTE_ID,
                builder("FDS 更新 " + (ver ?: ""), "准备下载……").setOngoing(true).build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } catch (e: Exception) {
            // 系统给后台下载的时间用完了；打开 FDS 后会重新给
            message = "系统暂时不让在后台下载，回到 FDS 再试"
            p.edit().putBoolean("update_dl_failed", true).apply()
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY
        if (ver == null || url == null || paused(p)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        overtime = false
        version = ver
        message = ""
        done = 0L
        total = 0L
        Thread {
            var ok = false
            try {
                ok = download(nm, p, ver, url)
            } catch (e: Throwable) {
                message = e.message ?: e.javaClass.simpleName
            }
            val gone = dropped(p, ver)
            if (gone) {
                val apk = Updater.apkFile(this, ver)
                File(apk.path + ".part").delete()
                apk.delete()
            }
            // 收尾和 onStartCommand 同在主线程，新的下载不会被这里误停
            android.os.Handler(mainLooper).post {
                running = false
                val rest = paused(p) && !ok && !gone
                val half = overtime && !ok && !gone && !rest
                if (gone || half || rest) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    nm.cancel(NOTE_ID)
                } else {
                    if (!ok) p.edit().putBoolean("update_dl_failed", true).apply()
                    stopForeground(STOP_FOREGROUND_DETACH)
                    val n = if (ok) builder("FDS " + ver + " 下载好了", "点这里回到 FDS，在“设置”页点“安装”")
                    else builder("FDS 更新没下载成功", "回到 FDS 的“设置”页，点“重新下载”")
                    nm.notify(
                        NOTE_ID,
                        n.setSmallIcon(android.R.drawable.stat_sys_download_done).setOngoing(false).setAutoCancel(true).build()
                    )
                }
                if (half) nm.notify(NOTE_ID, builder("FDS 更新下到一半", "点这里回到 FDS，会从断的地方接着下").setAutoCancel(true).build())
                stopSelf()
                if (gone && p.getString("update_dl_ver", null) != null && !paused(p)) try { start(applicationContext) } catch (_: Exception) { }
            }
        }.start()
        return START_NOT_STICKY
    }

    /** 安卓 15 起，后台下载一天累计有上限。到了就马上让出来，下好的部分留着，回到 FDS 会接着下。 */
    override fun onTimeout(startId: Int, fgsType: Int) {
        overtime = true
        interrupt()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** 断点续传 + 自动重试，成功返回 true。 */
    private fun download(nm: NotificationManager, p: android.content.SharedPreferences, ver: String, url: String): Boolean {
        val apk = Updater.apkFile(this, ver)
        UpdateStorage.prune(apk)
        if (apk.exists()) {
            UpdateStorage.checkSize(0, apk.length())
            return true
        }
        val part = File(apk.path + ".part")
        val urls = Updater.candidates(this, url)
        for (attempt in 0 until 30) {
            if (halt(p, ver)) return false
            // 每个地址先试 2 次，不行换下一个（直连 → 镜像），已下载的部分接着用
            val cur = urls[(attempt / 2) % urls.size]
            try {
                val have = if (part.exists()) part.length() else 0L
                UpdateStorage.checkSize(have, 0)
                val conn = URL(cur).openConnection() as HttpURLConnection
                connection = conn
                try {
                    conn.connectTimeout = 15_000
                    conn.readTimeout = 30_000
                    conn.setRequestProperty("User-Agent", "FDS-Android")
                    if (have > 0) conn.setRequestProperty("Range", "bytes=$have-")
                    val code = conn.responseCode
                    if (code == 416 && have > 0) {
                        if (conn.getHeaderField("Content-Range") == "bytes */$have") return part.renameTo(apk)
                        if (!part.delete()) throw IOException("无法重置下载")
                        continue
                    }
                    if (code != 200 && code != 206) throw IOException("服务器返回 $code")
                    val append = code == 206
                    val len = conn.contentLengthLong
                    val base = if (append) have else 0L
                    if (len >= 0) UpdateStorage.checkSize(base, len)
                    total = if (append) UpdateStorage.rangeTotal(have, len, conn.getHeaderField("Content-Range"))
                        else len.coerceAtLeast(0)
                    done = base
                    if (total > 0) p.edit().putLong("update_dl_total", total).apply()
                    var lastNote = 0L
                    conn.inputStream.use { ins ->
                        FileOutputStream(part, append).use { out ->
                            UpdateStorage.copy(ins, out, base) { bytes ->
                                done = bytes
                                if (halt(p, ver)) throw Cancelled()
                                val now = System.currentTimeMillis()
                                if (now - lastNote > 800) {
                                    lastNote = now
                                    message = ""
                                    val pct = if (total > 0) (done * 100 / total).toInt() else 0
                                    nm.notify(
                                        NOTE_ID,
                                        builder("FDS 更新 $ver", if (total > 0) "下载中 $pct%" else "下载中……")
                                            .setOngoing(true).setProgress(100, pct, total <= 0).build()
                                    )
                                }
                            }
                        }
                    }
                } finally {
                    connection = null
                    conn.disconnect()
                }
                if (total > 0 && part.length() != total) throw IOException("文件不完整，继续下载")
                if (!part.renameTo(apk)) throw IOException("保存文件失败")
                return true
            } catch (e: Cancelled) {
                return false
            } catch (e: UpdateStorage.Full) {
                part.delete()
                throw e
            } catch (e: Exception) {
                if (halt(p, ver)) return false
                message = e.message ?: e.javaClass.simpleName
                try { Thread.sleep(3000) } catch (ie: InterruptedException) { return false }
            }
        }
        return false
    }
}
