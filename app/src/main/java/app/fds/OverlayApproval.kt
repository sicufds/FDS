package app.fds

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference

/**
 * Asks the user "allow this action?" with a small dialog drawn OVER whatever app is open,
 * so the user can see and answer it even while the AI is working in another app.
 * Without overlay permission it is shown as a full page plus a notification.
 * Fail-closed: any error means "no". 手机里的智能体的任务，一分钟没人回应就收起弹窗，在通知栏里再等 10 分钟；其他情况到时间就算拒绝。
 */
class OverlayApproval(context: Context, private val popupSec: Long = 60L) : Approver {
    private val appContext = context.applicationContext
    private val ui = Handler(Looper.getMainLooper())

    /** 这个任务已经白等过一次：用户不在，后面的不再等 10 分钟。 */
    @Volatile private var absent = false
    private val waits = java.util.concurrent.ConcurrentHashMap.newKeySet<CompletableFuture<Int>>()

    override fun reset() { absent = false }

    /** 用户按了停止：正在等的确认当场作废，不用等到时间。 */
    override fun abort() { for (w in waits) if (!mine.containsKey(w)) w.complete(ApprovalCard.DENY) }

    /** 每个插件自己在等的确认，和它被停过几次。 */
    private val mine = java.util.concurrent.ConcurrentHashMap<CompletableFuture<Int>, String>(); private val stops = java.util.concurrent.ConcurrentHashMap<String, Int>()
    override fun abort(role: String) { stops.merge(role, 1, Int::plus); for ((w, r) in mine) if (r == role) w.complete(ApprovalCard.DENY) }
    /** 几个插件和智能体同时要问时，一个一个弹，不叠在一起。 */
    private val one = java.util.concurrent.locks.ReentrantLock(true)

    override fun ask(toolId: String, summary: String): Boolean {
        if (socialBlocked(toolId, summary)) return false
        return card(toolId, summary) != ApprovalCard.DENY
    }

    /** 0 拒绝 / 1 仅此次 / 2 本次任务内这个范围不再问。 */
    override fun askTask(toolId: String, summary: String, scope: String): Int =
        if (socialBlocked(toolId, summary)) 0 else card(toolId, summary, "本次任务不再询问", "勾选后放行：$scope")

    override fun askCarry(toolId: String, summary: String): Int {
        if (socialBlocked(toolId, summary)) return 0
        return when (card(toolId, summary, app.fds.core.cage.NotificationDelivery.releaseLabel("本次任务"))) {
            ApprovalCard.ALLOW -> 1
            ApprovalCard.ALLOW_CHECKED -> 3
            else -> 0
        }
    }

    override fun askFresh(toolId: String, summary: String): Boolean =
        !socialBlocked(toolId, summary) && card(toolId, summary) != ApprovalCard.DENY

    /** 外部智能体的一步操作：0 拒绝 / 1 仅此次 / 2 勾选了 check / -1 没人回应。check 为空时没有勾选行。 */
    internal fun askRelay(spec: ApprovalCard.Spec): Int = app.fds.core.kernel.SelfGuard.during { guarded(spec, ApprovalCard.UNANSWERED) }
    internal fun relaySpec(agent: String, toolId: String, summary: String, check: String = "", scope: String = "") = spec(toolId, summary, check, scope, agent)

    /** 在用户自己的社交账号里点“发送”这类按钮：直接拦。Claude 连接也用它。 */
    fun socialBlocked(toolId: String, summary: String): Boolean = SocialGuard.blockedHere(appContext, toolId, summary)

    /** 手机里的角色显示它的头像和级别；外部智能体只显示名字，级别由调用方写明。 */
    private fun card(toolId: String, summary: String, check: String = "", note: String = ""): Int {
        val s = spec(toolId, summary, check, note, null)
        // 插件运行时用户就在旁边；外部智能体的等待由它自己的入口负责
        if (app.fds.RemoteCaller.active) return show(s)
        val role = app.fds.plugin.Plugins.caller
        if (role != null) { val was = stops[role]; return alone { if (stops[role] != was) ApprovalCard.DENY else app.fds.core.kernel.SelfGuard.during { guarded(s, ApprovalCard.DENY, role = role) } } }
        val first = alone { app.fds.core.kernel.SelfGuard.during { guarded(s, ApprovalCard.UNANSWERED, true) } }
        return if (first != ApprovalCard.UNANSWERED) first else hold(s)
    }

    private fun alone(show: () -> Int): Int { try { one.lockInterruptibly() } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return ApprovalCard.DENY }; return try { show() } finally { one.unlock() } }

    /** 没人回应：任务停在这一步，请求留在通知栏里，内容和弹窗是同一份。用户点了才继续，权限在执行前由 Core 重新核对。 */
    private fun hold(spec: ApprovalCard.Spec): Int {
        if (absent || !HeldApprovals.canShow(appContext)) return ApprovalCard.DENY
        val decision = CompletableFuture<Int>()
        val item = HeldApprovals.requests.add(HeldApprovals.TASK, java.util.UUID.randomUUID().toString(), spec, { !decision.isDone }) { c -> decision.complete(c); true to "" }
            ?: return ApprovalCard.DENY
        waits.add(decision); HeldApprovals.post(appContext, item)
        AssistantSignals.waiting?.invoke(true)
        try {
            while (true) {
                try { return decision.get(500, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: java.util.concurrent.TimeoutException) { }
                when (HeldApprovals.requests.state(item.id)) {
                    app.fds.relay.HeldRequests.State.WAITING, app.fds.relay.HeldRequests.State.RUNNING, app.fds.relay.HeldRequests.State.DONE -> {}
                    app.fds.relay.HeldRequests.State.REFUSED -> return ApprovalCard.DENY
                    else -> { absent = true; return ApprovalCard.DENY }
                }
            }
        } catch (_: Exception) { return ApprovalCard.DENY } finally {
            waits.remove(decision); decision.complete(ApprovalCard.DENY)
            HeldApprovals.requests.withdraw(item.id); HeldApprovals.cancel(appContext, item.id)
            AssistantSignals.waiting?.invoke(false)
        }
    }

    private fun spec(toolId: String, summary: String, check: String, note: String, who: String?): ApprovalCard.Spec {
        val (headline, body) = ApprovalCard.split(summary)
        val plugin = if (who != null || app.fds.RemoteCaller.active) null else app.fds.plugin.Plugins.caller
        val role = if (who != null || app.fds.RemoteCaller.active) null else plugin ?: try {
            Characters.activeId(appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)) } catch (_: Exception) { null }
        return ApprovalCard.Spec(if (plugin == null) ApprovalCard.TEMP else ApprovalCard.PLUGIN, who ?: plugin?.let { Characters.nameOf(appContext, it) } ?: app.fds.RemoteCaller.label(), headline, body, toolId, role,
            role?.let { try { CageAccess.effective(appContext, Principals.localId(it)) } catch (_: Exception) { null } },
            check = check, noteOn = note, noteOff = note)
    }

    /** 弹出并等用户回答，见 [ApprovalCard]。没有悬浮窗权限时改用整页确认；一分钟没回答、出错，都算拒绝。只能在后台线程调用。 */
    internal fun show(spec: ApprovalCard.Spec): Int = app.fds.core.kernel.SelfGuard.during { guarded(spec, ApprovalCard.DENY) }

    /** silent：到时间没人回应时返回什么。task：手机里的智能体的任务，用户按停止时一起作废。 */
    private fun guarded(spec: ApprovalCard.Spec, silent: Int, task: Boolean = false, role: String? = null): Int {
        if (Looper.myLooper() == Looper.getMainLooper()) return ApprovalCard.DENY
        app.fds.tools.screen.TouchShield.releaseForUser(appContext)
        val decision = CompletableFuture<Int>()
        if (role != null) { mine[decision] = role; decision.whenComplete { _, _ -> mine.remove(decision) } }
        if (task) { waits.add(decision); decision.whenComplete { _, _ -> waits.remove(decision) } }
        val req = PromptBridge.Req(spec.title, card = spec, approval = decision)
        // 没有悬浮窗权限时改用整页确认和通知，不能不声不响地当成用户拒绝
        if (!Settings.canDrawOverlays(appContext) || PromptBridge.overlaysHidden()) return PromptBridge.show(appContext, req, decision, popupSec, silent)
        val holder = AtomicReference<View?>(null)
        AssistantSignals.waiting?.invoke(true)
        ui.post {
            try { holder.set(attach(spec, decision, task)) } catch (e: Exception) { decision.complete(ApprovalCard.DENY) }
        }
        return try {
            PromptBridge.awaitOverlay(appContext, decision, popupSec, silent, { holder.get() }, req) {
                ui.post { holder.getAndSet(null)?.let { v -> try { wm().removeView(v) } catch (e: Exception) { } } }
            }
        } catch (e: Exception) {
            ApprovalCard.DENY
        } finally {
            AssistantSignals.waiting?.invoke(false)
            ui.post { holder.get()?.let { v -> try { wm().removeView(v) } catch (e: Exception) { /* already gone */ } } }
        }
    }

    private fun wm(): WindowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private fun attach(spec: ApprovalCard.Spec, decision: CompletableFuture<Int>, task: Boolean = false): View {
        val m = appContext.resources.displayMetrics
        val box = ApprovalCard.view(appContext, spec, (m.heightPixels * 0.4).toInt()) { decision.complete(it)
            // 只有开了防误触的用户需要：拒绝立即生效，另给一个重新申请的入口
            if (it == ApprovalCard.DENY && task && app.fds.update.AntiMistouch.on(appContext)) HeldApprovals.denied(appContext, spec) }
        // Not focusable: the app underneath stays the "active window" for screen reading.
        val lp = WindowManager.LayoutParams(
            minOf((m.widthPixels * 0.88).toInt(), (420 * m.density).toInt()),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.CENTER
        wm().addView(box, lp)
        return box
    }
}
