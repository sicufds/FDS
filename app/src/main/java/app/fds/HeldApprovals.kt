package app.fds

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import app.fds.core.kernel.SelfGuard
import app.fds.relay.HeldRequests

/** 没来得及回应的请求留在通知栏里，见 [HeldRequests]。通知上不放「允许」按钮：必须点开看到完整内容再决定。 */
internal object HeldApprovals {
    val requests = HeldRequests({ android.os.SystemClock.elapsedRealtime() })
    private const val CHANNEL = "fds_confirm"
    private const val BASE = 4300
    const val EXTRA = "held"
    /** 手机里的智能体自己的任务：它停在这一步等，同意后由任务自己接着做，不另外报告结果。 */
    const val TASK = "task"

    private fun manager(c: Context) = c.getSystemService(NotificationManager::class.java)

    /** 通知发不出来就不留：用户看不到的请求不该一直有效。 */
    fun canShow(c: Context): Boolean = try {
        val nm = manager(c); channel(nm)
        nm.areNotificationsEnabled() && nm.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    } catch (_: Exception) { false }

    private fun channel(nm: NotificationManager) =
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "需要您确认", NotificationManager.IMPORTANCE_HIGH))

    fun post(c: Context, item: HeldRequests.Item) {
        val open = PendingIntent.getActivity(c, BASE + item.id, Intent(c, HeldApprovalActivity::class.java).putExtra(EXTRA, item.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        show(c, item.id, "${item.card.who}正在等待您的确认", what(item) + "\n10 分钟内有效，点击查看", HeldRequests.KEEP_MS, open)
    }

    /** 执行完告诉用户结果：这时智能体可能已经不在等了。 */
    fun done(c: Context, item: HeldRequests.Item) {
        if (item.owner == TASK) return
        val (ok, text) = item.result ?: return
        show(c, item.id, if (ok) "已执行" else "执行失败", what(item) + if (ok) "" else "\n" + text.take(200), if (ok) 60_000L else HeldRequests.KEEP_MS, null)
    }

    /** 正在等用户的那一步，给行动页显示。点开看到的和通知是同一页。 */
    fun open(c: Context, item: HeldRequests.Item) = c.startActivity(Intent(c, HeldApprovalActivity::class.java).putExtra(EXTRA, item.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    fun title(item: HeldRequests.Item) = what(item)

    const val AGAIN = "again"; private const val DENIED = 999
    /** 拒绝已经生效。如果是误触，用户点这条通知，智能体会重新核对并再次申请；这里不会批准任何操作。 */
    fun denied(c: Context, card: ApprovalCard.Spec) { val what = card.headline.takeIf { it != ApprovalCard.PLAIN } ?: card.body.lineSequence().first().take(60)
        show(c, DENIED, "已拒绝", "$what\n如为误触，点击此处重新申请这一步", 120_000L, PendingIntent.getActivity(c, BASE + DENIED, Intent(c, HeldApprovalActivity::class.java).putExtra(AGAIN, what)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)) }
    fun again(c: Context, what: String) { cancel(c, DENIED)
        val ok = (c.applicationContext as FdsApp).runner.supplement("刚才拒绝「$what」属于误触。请重新核对当前状态；如仍需要，请再次申请，获得批准后方可执行。")
        android.widget.Toast.makeText(c, if (ok) "已通知智能体重新申请" else "任务已结束，请重新发起任务", android.widget.Toast.LENGTH_LONG).show() }

    fun cancel(c: Context, id: Int) { try { manager(c).cancel(BASE + id) } catch (_: Exception) { } }

    private fun what(item: HeldRequests.Item) = item.card.headline.takeIf { it != ApprovalCard.PLAIN } ?: item.card.body.lineSequence().first().take(60)

    private fun show(c: Context, id: Int, title: String, text: String, forMs: Long, open: PendingIntent?) {
        try {
            val nm = manager(c); channel(nm)
            nm.notify(BASE + id, Notification.Builder(c, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title).setContentText(text.lineSequence().first()).setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open).setAutoCancel(open == null).setOnlyAlertOnce(true).setTimeoutAfter(forMs).build())
        } catch (_: Exception) { }
    }
}

/**
 * 从通知点开的确认页，内容和弹窗是同一份。直接返回等于还没决定，请求继续留在通知栏；只有点了允许或拒绝才算回答。
 * 页面显示期间 AI 不能点击屏幕，不能替用户点「允许」。
 */
class HeldApprovalActivity : Activity() {
    private var id = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        load(intent)
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); load(intent) }

    private fun load(from: Intent) {
        from.getStringExtra(HeldApprovals.AGAIN)?.let { HeldApprovals.again(this, it); finish(); return }
        id = from.getIntExtra(HeldApprovals.EXTRA, 0)
        val item = HeldApprovals.requests.open(id)
        if (item == null) {
            HeldApprovals.cancel(this, id)
            android.widget.Toast.makeText(this, "该请求已失效，未执行", android.widget.Toast.LENGTH_LONG).show()
            finish(); return
        }
        app.fds.tools.screen.TouchShield.releaseForUser(this)
        setContentView(ApprovalCard.page(this, ApprovalCard.view(this, item.card, (resources.displayMetrics.heightPixels * 0.45).toInt()) { choice -> answer(item.id, choice) }))
    }

    private fun answer(id: Int, choice: Int) {
        val app = applicationContext
        HeldApprovals.cancel(app, id)
        // 执行可能要很久（推送、下载），不能占着界面
        Thread({
            val item = HeldApprovals.requests.answer(id, choice)
            if (item?.state == HeldRequests.State.DONE) HeldApprovals.done(app, item)
        }, "fds-held").apply { isDaemon = true }.start()
        finish()
    }

    override fun onStart() { super.onStart(); SelfGuard.enter(this) }
    override fun onStop() { SelfGuard.leave(this); super.onStop() }
}
