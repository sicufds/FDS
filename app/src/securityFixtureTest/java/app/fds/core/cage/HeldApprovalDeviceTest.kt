package app.fds.core.cage

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.ApprovalCard
import app.fds.HeldApprovalActivity
import app.fds.HeldApprovals
import app.fds.core.kernel.SelfGuard
import app.fds.relay.HeldRequests.State
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

/** 没人回应的请求：真的出现在通知栏，点开能看到完整内容，返回不算回答，点允许才执行一次。 */
class HeldApprovalDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext

    private fun find(text: String): AccessibilityNodeInfo? {
        if (android.os.Build.VERSION.SDK_INT >= 34) inst.uiAutomation.clearCache()
        fun visit(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? { if (n == null) return null; if (n.text?.toString() == text) return n
            for (i in 0 until n.childCount) visit(n.getChild(i))?.let { return it }; return null }
        return visit(inst.uiAutomation.rootInActiveWindow)
    }
    private fun until(what: String, ok: () -> Boolean) { val end = System.currentTimeMillis() + 30_000; while (!ok()) { if (System.currentTimeMillis() > end) fail(what); Thread.sleep(150) } }
    private fun open(id: Int): Activity = inst.startActivitySync(Intent(ctx, HeldApprovalActivity::class.java).putExtra(HeldApprovals.EXTRA, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    private fun shown() = ctx.getSystemService(NotificationManager::class.java).activeNotifications.mapNotNull { it.notification.extras.getCharSequence("android.title")?.toString() }

    @Test fun unansweredRequestWaitsInTheShadeAndRunsOnceWhenAllowed() {
        check(ctx.packageName == "app.fds.android.securitytest")
        if (android.os.Build.VERSION.SDK_INT >= 33) inst.uiAutomation.grantRuntimePermission(ctx.packageName, "android.permission.POST_NOTIFICATIONS")
        assertTrue(HeldApprovals.canShow(ctx))
        val runs = AtomicInteger()
        val item = HeldApprovals.requests.add("ext:test", "k", ApprovalCard.Spec(ApprovalCard.TEMP, "测试智能体", "推送到 GitHub", "sicufds/demo"), { true }) { runs.incrementAndGet(); true to "ok" }!!
        HeldApprovals.post(ctx, item); until("notification") { "测试智能体正在等待您的确认" in shown() }

        val first = open(item.id); until("card") { find("推送到 GitHub") != null }
        assertTrue("AI taps must be blocked while this page is open", SelfGuard.active())
        inst.runOnMainSync { first.finish() }; until("closed") { first.isDestroyed }
        assertEquals(State.WAITING, item.state); assertEquals(0, runs.get())

        open(item.id); until("allow button") { find("允许") != null }
        var n = find("允许"); while (n != null && !n.isClickable) n = n.parent
        assertTrue(n!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        until("ran") { item.state == State.DONE }; assertEquals(1, runs.get()); until("result notification") { "已执行" in shown() }
        assertEquals(true to "ok", HeldApprovals.requests.result("ext:test", item.id, 0))
        HeldApprovals.cancel(ctx, item.id)

        // 已经回答过的点开就关掉，不会再执行
        ctx.startActivity(Intent(ctx, HeldApprovalActivity::class.java).putExtra(HeldApprovals.EXTRA, item.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Thread.sleep(1500); assertNull(find("推送到 GitHub")); assertEquals(1, runs.get())
    }
}
