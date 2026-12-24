package app.fds.tools.device

import android.app.Notification
import android.content.Context
import android.service.notification.NotificationListenerService
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.screen.ScreenPrivacy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Lets FDS see the notifications currently showing. Nothing is stored; the user must switch it on in system
 * settings ("notification access") and in FDS.
 */
class FdsNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        instance = this
    }

    override fun onListenerDisconnected() {
        instance = null
    }

    /** AI 自己账号的应用来了新通知（有人回它）：交给“出门玩”决定要不要专门去回。 */
    override fun onNotificationPosted(sbn: android.service.notification.StatusBarNotification?) {
        try {
            val n = sbn ?: return
            if (n.isOngoing || n.packageName == packageName) return
            // QQ：AI 自己的账号收到的消息记进收件箱，不用打开 QQ 读屏
            if (n.packageName in app.fds.ChatInbox.CHAT_APPS) {
                val got = app.fds.ChatInbox.onPosted(applicationContext, n)
                return
            }
            val ex = n.notification?.extras ?: return
            val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            if (title.isBlank() && text.isBlank()) return
        } catch (e: Throwable) { }
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        var instance: FdsNotificationListener? = null
    }
}

/** Source admission uses the actual system-owned notification package, never the displayed label. */
internal fun notificationSourceAllowed(pkg: String): Boolean =
    pkg.isNotBlank() && app.fds.CageRuntime.sourceAllowed(pkg) && (!app.fds.core.execution.ScopedResourceContext.active() ||
        app.fds.core.execution.ScopedResourceContext.allowsScreen(pkg))

/** notifications.read: the notifications currently in the shade (app, title, text). */
class ReadNotificationsTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "notifications.read",
        version = 1,
        name = "读取通知",
        description = "读取通知栏里现在显示的通知（应用名、标题、内容），最多 20 条。银行/支付类应用的通知不会返回，疑似验证码的内容会被隐藏。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM,
        requiredCapabilities = setOf(Capability.NOTIFICATIONS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 5_000,
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "读取通知栏"

    override fun execute(arguments: JsonObject): JsonObject {
        val listener = FdsNotificationListener.instance
            ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "notification access is not enabled")
        val pm = appContext.packageManager
        val active = try {
            listener.activeNotifications?.toList() ?: emptyList()
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "could not read notifications")
        }
        fun allowed(pkg: String) = notificationSourceAllowed(pkg) && !ScreenPrivacy.isProtected(pkg)
        val items = active
            .filter { it.packageName != appContext.packageName }
            .filter { allowed(it.packageName) }
            .filter { it.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
            .sortedByDescending { it.postTime }
            .take(20)
        // Recheck before accessing payload, and once again before returning each item.
        val admitted = ArrayList<Pair<String, JsonObject>>()
        for (n in items) {
            if (!allowed(n.packageName)) continue
            val extras = n.notification.extras
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            var text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            if (looksSensitive(title + " " + text)) text = "[可能含验证码，已隐藏]"
            val label = try {
                pm.getApplicationLabel(pm.getApplicationInfo(n.packageName, 0)).toString()
            } catch (e: Exception) {
                n.packageName
            }
            if (!allowed(n.packageName)) continue
            admitted.add(n.packageName to buildJsonObject {
                put("app", label)
                put("title", title.take(80))
                put("text", text.take(200))
            })
        }
        // Keep source metadata internally until publication; counts include only visible items.
        val visible = buildJsonArray {
            for ((pkg, item) in admitted) if (allowed(pkg)) add(item)
        }
        return buildJsonObject {
            put("count", visible.size)
            put("notifications", visible)
        }
    }

    private fun looksSensitive(s: String): Boolean {
        val t = s.lowercase()
        return t.contains("验证码") || t.contains("校验码") || t.contains("动态码") ||
            t.contains("verification code") || t.contains("one-time") || t.contains("otp")
    }
}
