package app.fds

import android.os.Handler
import android.os.Looper

/**
 * 卡顿记录：只在 FDS 界面在前台时运行。每秒让主线程“应一声”，如果主线程迟迟没应（卡住超过 0.8 秒），
 * 就把主线程当时在干什么写进日志。这样用户说“卡”，翻日志就能看到卡在哪，不用靠猜。
 */
object StallWatch {
    private const val LIMIT_MS = 800L
    private const val MAX_NOTES = 30

    @Volatile private var running = false
    private var thread: Thread? = null

    fun start(app: FdsApp) {
        if (running) return
        running = true
        val main = Looper.getMainLooper()
        val handler = Handler(main)
        val t = Thread {
            var notes = 0
            while (running) {
                val sent = System.currentTimeMillis()
                val box = java.util.concurrent.atomic.AtomicLong(0L)
                handler.post { box.set(System.currentTimeMillis()) }
                try { Thread.sleep(1000) } catch (e: InterruptedException) { return@Thread }
                if (!running) return@Thread
                if (box.get() == 0L) {
                    // 一秒了主线程还没应：卡住了。再等它应，记下总共卡了多久
                    val trace = main.thread.stackTrace
                    while (running && box.get() == 0L && System.currentTimeMillis() - sent < 15_000) {
                        try { Thread.sleep(100) } catch (e: InterruptedException) { return@Thread }
                    }
                    val stalled = (if (box.get() != 0L) box.get() else System.currentTimeMillis()) - sent
                    if (stalled >= LIMIT_MS && notes < MAX_NOTES) {
                        notes++
                        val mine = trace.filter { it.className.startsWith("app.fds") }.take(4)
                        val shown = (if (mine.isEmpty()) trace.take(4) else mine).joinToString(" | ") {
                            it.className.substringAfterLast('.') + "." + it.methodName + ":" + it.lineNumber
                        }
                        try { app.log.add("【卡顿】界面停了约 " + stalled + " 毫秒，当时在：" + shown) } catch (e: Throwable) { }
                        // 1.9.106：另存最近 10 次，给「一键自检」直接看（不用翻日志）
                        try { record(app, stalled, shown) } catch (e: Throwable) { }
                    }
                }
            }
        }
        t.isDaemon = true
        t.name = "fds-stall-watch"
        thread = t
        t.start()
    }

    private const val KEY = "stall_recent"

    private fun record(c: android.content.Context, ms: Long, where: String) {
        val p = c.getSharedPreferences("fds_prefs", android.content.Context.MODE_PRIVATE)
        val old = p.getString(KEY, "").orEmpty().split('\n').filter { it.isNotBlank() }
        val line = System.currentTimeMillis().toString() + "|" + ms + "|" + where.take(200)
        p.edit().putString(KEY, (old + line).takeLast(10).joinToString("\n")).apply()
    }

    /** 最近几次卡顿：(时间, 毫秒, 卡在哪)。 */
    fun recent(c: android.content.Context): List<Triple<Long, Long, String>> =
        c.getSharedPreferences("fds_prefs", android.content.Context.MODE_PRIVATE).getString(KEY, "").orEmpty().split('\n').mapNotNull {
            val a = it.split('|', limit = 3); if (a.size < 3) null else Triple(a[0].toLongOrNull() ?: 0L, a[1].toLongOrNull() ?: 0L, a[2])
        }

    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
    }
}
