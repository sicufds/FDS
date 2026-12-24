package app.fds

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.fds.tools.screen.FdsAccessibilityService
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Android hides every floating window while the system Settings (and a few other protected pages) are in front,
 * so approval and question boxes drawn as floating windows cannot be seen there. In that case they are shown
 * as a normal full page (PromptActivity) instead, plus a notification. Nothing is bypassed: the user sees and answers it.
 */
object PromptBridge {
    /** 提问：body、options、answer。授权：card、approval。 */
    internal class Req(
        val title: String,
        val body: String = "",
        val options: List<String> = emptyList(),
        val answer: CompletableFuture<String?>? = null,
        val card: ApprovalCard.Spec? = null,
        val approval: CompletableFuture<Int>? = null
    ) {
        /** 正在显示它的整页，由页面自己填。 */
        @Volatile var close: (() -> Unit)? = null
    }

    @Volatile
    internal var pending: Req? = null

    private val HIDING = listOf("settings", "permissioncontroller", "packageinstaller", "securitycenter", "safecenter",
        "documentsui", "intentresolver", "filemanager", "systemmanager", "nbu.files")

    /** True when the page in front is one where Android hides floating windows. */
    fun overlaysHidden(): Boolean {
        val pkg = FdsAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString()?.lowercase() ?: return false
        return HIDING.any { it in pkg }
    }

    /**
     * 浮窗已经画出来后再等答案：每 2 秒看一眼浮窗是不是被系统藏起来了（进了设置、文件选择器等页面），
     * 被藏了就改用整页确认（加通知），不会一直卡着等一个用户看不见的框。
     */
    internal fun <T> awaitOverlay(context: Context, future: CompletableFuture<T>, totalSec: Long, fallback: T, view: () -> android.view.View?, req: Req, onSwitch: () -> Unit): T {
        val end = System.currentTimeMillis() + totalSec * 1000
        while (true) {
            val left = end - System.currentTimeMillis()
            if (left <= 0) return fallback
            try {
                return future.get(minOf(left, 2000L), TimeUnit.MILLISECONDS)
            } catch (e: java.util.concurrent.TimeoutException) {
                // 还没回答：看看浮窗还在不在
            } catch (e: Exception) {
                return fallback
            }
            val v = view()
            val hidden = overlaysHidden() || (v != null && (v.windowVisibility != android.view.View.VISIBLE || !v.isShown))
            if (hidden) {
                onSwitch()
                val rest = ((end - System.currentTimeMillis()) / 1000).coerceAtLeast(30)
                return show(context, req, future, rest, fallback)
            }
        }
    }

    /** Shows the request as a full page and waits. Call from a background thread. */
    internal fun <T> show(context: Context, req: Req, future: CompletableFuture<T>, timeoutSec: Long, fallback: T): T {
        val app = context.applicationContext
        pending = req
        AssistantSignals.waiting?.invoke(true)
        val intent = Intent(app, PromptActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            app.startActivity(intent)
        } catch (e: Exception) {
            // the notification below still lets the user get there
        }
        notify(app, req.title, intent)
        return try {
            future.get(timeoutSec, TimeUnit.SECONDS)
        } catch (e: Exception) {
            fallback
        } finally {
            pending = null
            req.close?.invoke()
            AssistantSignals.waiting?.invoke(false)
            try {
                app.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
            } catch (e: Exception) {
                // ignore
            }
        }
    }

    private fun notify(app: Context, title: String, intent: Intent) {
        try {
            val nm = app.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "需要你确认", NotificationManager.IMPORTANCE_HIGH))
            val tap = PendingIntent.getActivity(app, 2, intent, PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(app, CHANNEL)
                .setContentTitle(title)
                .setContentText("AI 在等你确认，点这里回答")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build()
            nm.notify(NOTIFICATION_ID, n)
        } catch (e: Exception) {
            // no notification permission: the page itself is enough
        }
    }

    private const val CHANNEL = "fds_confirm"
    private const val NOTIFICATION_ID = 4242
}
