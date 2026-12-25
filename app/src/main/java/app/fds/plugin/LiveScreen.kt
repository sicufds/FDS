package app.fds.plugin

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.view.WindowManager
import app.fds.FdsApp
import app.fds.core.kernel.SelfGuard
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * 连续的屏幕画面，走系统的录屏通道：画面有变化就送来一帧，只在内存里留最新的一帧，不写文件。
 * 每次开始都由系统弹窗问用户，用户可以只共享一个应用；用户给某个插件开了「直接看屏幕」就不再弹。这里只负责拿到画面，能不能交给插件由 [LiveDesk] 判断。
 */
internal class LiveScreen private constructor(private val c: Context, private val projection: MediaProjection, private val scale: Float) {
    private val thread = HandlerThread("fds-live").apply { start() }
    private val ui = Handler(thread.looper)
    private val lock = Object()
    private var latest: Image? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private val screens = c.getSystemService(DisplayManager::class.java)
    /** 画面对应屏幕上多大一块；只共享一个小窗口时比屏幕小。 */
    @Volatile var width = 0; private set
    @Volatile var height = 0; private set
    @Volatile private var full = true
    @Volatile var over = false; private set

    private val ends = object : MediaProjection.Callback() {
        override fun onStop() { close() }
        override fun onCapturedContentResize(w: Int, h: Int) { val (a, b) = size(c); full = w == a && h == b; fit(w, h) }
    }
    private val turns = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) { if (id == android.view.Display.DEFAULT_DISPLAY && full) size(c).let { (w, h) -> fit(w, h) } }
    }

    private fun begin() {
        val (w, h) = size(c)
        projection.registerCallback(ends, ui); screens.registerDisplayListener(turns, ui)
        val r = room(w, h)
        // 安卓 14 起一次同意只能建一个，转屏、换大小都在它上面改
        display = projection.createVirtualDisplay("FDS", r.width, r.height, c.resources.displayMetrics.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, ui)
        if (display == null) { close(); throw IllegalStateException("系统没有给画面，请再运行一次。") }
    }

    private fun room(w: Int, h: Int): ImageReader {
        val r = ImageReader.newInstance(maxOf(1, (w / scale).toInt()), maxOf(1, (h / scale).toInt()), PixelFormat.RGBA_8888, 4)
        r.setOnImageAvailableListener({ from -> synchronized(lock) {
            if (over || from !== reader) return@synchronized
            val i = try { from.acquireLatestImage() } catch (_: Exception) { null } ?: return@synchronized
            latest?.close(); latest = i; lock.notifyAll()
        } }, ui)
        synchronized(lock) { latest?.close(); latest = null; reader = r; width = w; height = h }
        return r
    }

    private fun fit(w: Int, h: Int) {
        if (over || w <= 0 || h <= 0 || (w == width && h == height)) return
        val old = reader; val r = room(w, h)
        try { display?.resize(r.width, r.height, c.resources.displayMetrics.densityDpi); display?.surface = r.surface } catch (_: Exception) { close() }
        old?.close()
    }

    /** 让系统重新送一帧。画面静止时系统不会主动送，换了应用之后要靠它拿到新应用的第一帧。 */
    fun again(delayMs: Long) { ui.postDelayed({ if (!over) try { display?.surface = null; display?.surface = reader?.surface } catch (_: Exception) { } }, delayMs) }

    /** 取比 after（系统时间，纳秒）更新的一帧，最多等 waitMs。没有就返回空。 */
    fun grab(after: Long, waitMs: Long, ox: Int = 0, oy: Int = 0): Pair<Long, Frame>? {
        val end = System.nanoTime() + waitMs * 1_000_000
        synchronized(lock) {
            while (true) {
                if (over) return null
                val i = latest
                if (i != null && i.timestamp > after) return i.timestamp to copy(i, ox, oy)
                val left = (end - System.nanoTime()) / 1_000_000
                if (left <= 0) return null
                lock.wait(left)
            }
        }
    }

    private fun copy(i: Image, ox: Int, oy: Int): Frame {
        val p = i.planes[0]; val row = p.rowStride / 4; val from = p.buffer.order(ByteOrder.LITTLE_ENDIAN).asIntBuffer(); val o = IntArray(i.width * i.height)
        for (y in 0 until i.height) { from.position(y * row); from.get(o, y * i.width, i.width) }
        return Frame(i.width, i.height, o, scale, ox, oy)
    }

    fun close() {
        synchronized(lock) { if (over) return; over = true; latest?.close(); latest = null; lock.notifyAll() }
        try { screens.unregisterDisplayListener(turns) } catch (_: Exception) { }
        try { display?.release() } catch (_: Exception) { }
        try { reader?.close() } catch (_: Exception) { }
        try { projection.unregisterCallback(ends); projection.stop() } catch (_: Exception) { }
        c.stopService(Intent(c, LiveScreenService::class.java)); thread.quitSafely()
        synchronized(LiveScreen) { if (now === this) now = null }
    }

    /** 正在等用户回答的那一次。 */
    internal class Ask(val title: String, val scale: Float) { val answer = CompletableFuture<LiveScreen>() }

    companion object {
        @Volatile internal var ask: Ask? = null
        @Volatile private var now: LiveScreen? = null

        fun size(c: Context): Pair<Int, Int> = c.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds.let { it.width() to it.height() }

        /** 弹出系统的同意窗口，等用户回答。direct：用户开过「直接看屏幕」，这一次不弹；没弄成就照常弹。只能在后台线程调用；说明可以直接给用户看。 */
        fun open(c: Context, title: String, scale: Float, direct: Boolean = false, stopped: () -> Boolean): LiveScreen {
            now?.close(); if (direct) LiveShare.lift(c) else LiveShare.back(c)
            val a = Ask(title, scale); ask = a
            // 系统的同意窗口只能由用户本人点，这期间谁也不能代点
            return SelfGuard.during {
                try {
                    c.startActivity(Intent(c, LiveAskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    var got: LiveScreen? = null
                    while (got == null) {
                        if (stopped()) throw IllegalStateException("已停止")
                        got = try { a.answer.get(200, TimeUnit.MILLISECONDS) } catch (_: java.util.concurrent.TimeoutException) { null }
                    }
                    got
                } catch (e: java.util.concurrent.ExecutionException) { throw IllegalStateException(e.cause?.message ?: "没有开始看屏幕")
                } finally { ask = null; a.answer.cancel(false); LiveShare.back(c) }
            }
        }

        internal fun start(c: Context, a: Ask, code: Int, data: Intent) {
            try {
                val p = c.getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data) ?: throw IllegalStateException("系统没有给画面，请再运行一次。")
                val s = LiveScreen(c.applicationContext, p, a.scale)
                // 和系统的回调放在同一条线程上，画面还没建好就转屏也不会乱
                s.ui.post {
                    try { s.begin(); synchronized(LiveScreen) { now = s }
                        // 等的人已经走了（按了停止），就不留着
                        if (!a.answer.complete(s)) s.close()
                    } catch (e: Exception) { s.close(); a.answer.completeExceptionally(e) }
                }
            } catch (e: Exception) { a.answer.completeExceptionally(e); c.stopService(Intent(c, LiveScreenService::class.java)) }
        }
    }
}

/**
 * 「直接看屏幕」：用户在插件页里给这个插件打开，它开始看屏幕时系统就不再弹「共享屏幕」。插件和智能体都改不了。
 * 系统的开关是给整个 FDS 的，所以只在开始的那一下打开，马上还原，别的插件照样要问。FDS 自己的权限判断不受影响。
 */
internal object LiveShare {
    private const val KEY = "plugin_share"; private const val OPEN = "plugin_share_open"
    private fun prefs(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    fun on(c: Context, id: String) = id in prefs(c).getStringSet(KEY, null).orEmpty()
    @Synchronized fun put(c: Context, id: String, on: Boolean) { val s = prefs(c).getStringSet(KEY, null).orEmpty(); prefs(c).edit().putStringSet(KEY, if (on) s + id else s - id).commit() }
    fun ready() = can()

    /** 测试里换成别的办法。 */
    @Volatile internal var can: () -> Boolean = { app.fds.tools.shizuku.ShizukuShell.ready() }
    @Volatile internal var turn: (Context, Boolean) -> Boolean = { c, on -> app.fds.tools.shizuku.ShizukuShell.share(c.packageName, on) }
    /** 先记下来再打开：中途 FDS 被结束，下一次也知道要还原。 */
    internal fun lift(c: Context): Boolean { prefs(c).edit().putBoolean(OPEN, true).commit(); return turn(c, true) }
    internal fun back(c: Context) { if (prefs(c).getBoolean(OPEN, false) && turn(c, false)) prefs(c).edit().remove(OPEN).commit() }
}

/** 只用来弹出系统的「共享屏幕」窗口，自己没有内容。 */
class LiveAskActivity : Activity() {
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        if (LiveScreen.ask == null) { finish(); return }
        if (saved == null) @Suppress("DEPRECATION") startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 1)
    }
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        val a = LiveScreen.ask
        if (a != null) {
            if (result == RESULT_OK && data != null) try { startForegroundService(Intent(this, LiveScreenService::class.java).putExtra(LiveScreenService.CODE, result).putExtra(LiveScreenService.DATA, data)) }
                catch (e: Exception) { a.answer.completeExceptionally(IllegalStateException("看屏幕的服务没有启动，请再运行一次。")) }
            else a.answer.completeExceptionally(IllegalStateException("你没有同意共享屏幕。"))
        }
        finish()
    }
    override fun onDestroy() { super.onDestroy(); if (isFinishing) overridePendingTransition(0, 0) }
}

/** 看屏幕期间必须有的前台服务：通知栏一直能看到是哪个插件在看，点一下就停。 */
class LiveScreenService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == STOP) { (applicationContext as FdsApp).runner.cancel(); return START_NOT_STICKY }
        val a = LiveScreen.ask; @Suppress("DEPRECATION") val data = i?.getParcelableExtra<Intent>(DATA)
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "插件看屏幕", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, LiveScreenService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        startForeground(NOTE, Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("插件「${a?.title ?: ""}」正在看屏幕").setContentText("画面只在这台手机里用").setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止", stop).build()).build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        if (a == null || data == null) { stopSelf(); return START_NOT_STICKY }
        LiveScreen.start(this, a, i.getIntExtra(CODE, 0), data)
        return START_NOT_STICKY
    }

    companion object { const val CODE = "code"; const val DATA = "data"; const val STOP = "app.fds.LIVE_STOP"; private const val CHANNEL = "plugin_live"; private const val NOTE = 7296 }
}
