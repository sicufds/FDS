package app.fds

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast

/**
 * 1.9.133：AI 读屏幕（文字、元素、截图）时在屏幕上提示一下。不提示就像被偷看。
 * 所有调用方（手机里的 AI、远程伙伴）都经过同一个入口，所以谁看都会提示。同一种提示 15 秒内只出一次。
 */
object ScreenNotice {
    private val LOOK = setOf("screen.read", "screen.elements", "screen.wait_for", "screen.wait_text", "notifications.read", "clipboard.read")
    private const val GAP_MS = 15_000L
    @Volatile private var lastText = 0L
    @Volatile private var lastImage = 0L

    /** 1.9.147：提示里写清谁、用了哪个工具（FdsCore 里设置）。 */
    @Volatile var label: (String) -> String = { it }
    @Volatile var who: () -> String = { "AI" }

    fun text(who: String, id: String, label: String): String = "FDS：" + who + " " + when {
        id == "screen.read_image" || id == "screen.capture" -> "正在截取屏幕"
        id == "screen.wait_for" || id == "screen.wait_text" -> "正在等待屏幕出现指定文字"
        id == "screen.elements" -> "正在读取屏幕按钮"
        id == "notifications.read" -> "正在读取通知"
        id == "clipboard.read" -> "正在读取剪贴板"
        else -> "正在读取屏幕文字"
    } + "\n" + label

    fun onTool(c: Context, id: String) {
        val now = System.currentTimeMillis()
        val msg = try { text(who(), id, label(id)) } catch (e: Throwable) { "FDS：AI 正在读取屏幕" }
        when {
            id == "screen.read_image" || id == "screen.capture" -> { if (now - lastImage < GAP_MS) return; lastImage = now; show(c, msg) }
            id in LOOK -> { if (now - lastText < GAP_MS) return; lastText = now; show(c, msg) }
        }
    }

    // 以下只在主线程读写
    private val ui by lazy { Handler(Looper.getMainLooper()) }
    private var toast: Toast? = null
    private var current: (() -> Unit)? = null
    private var shownAt = 0L
    private var holding = 0
    private var waiting: (() -> Unit)? = null

    private fun show(c: Context, text: String) {
        ui.post {
            val display = {
                try { toast = Toast.makeText(c.applicationContext, text, Toast.LENGTH_SHORT).also { it.show() }; shownAt = System.currentTimeMillis() } catch (e: Throwable) { }
            }
            current = display
            if (holding > 0) waiting = display else display()
        }
    }

    /** 截图期间先把提示收起来，截完马上补上：图里不该有 FDS 自己的提示，但提示一定会出现。 */
    fun <T> aside(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val ready = java.util.concurrent.CountDownLatch(1)
        var cut = false
        ui.post {
            holding++
            if (holding == 1 && toast != null && System.currentTimeMillis() - shownAt < 3_000) {
                try { toast?.cancel() } catch (e: Throwable) { }
                toast = null; waiting = current; cut = true
            }
            ready.countDown()
        }
        try { ready.await(300, java.util.concurrent.TimeUnit.MILLISECONDS); if (cut) Thread.sleep(250) } catch (e: InterruptedException) { Thread.currentThread().interrupt() }
        try { return block() } finally {
            ui.post { holding--; if (holding == 0) { waiting?.invoke(); waiting = null } }
        }
    }
}
