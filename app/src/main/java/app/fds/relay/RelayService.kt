package app.fds.relay

import app.fds.side.SideScreen
import app.fds.tools.files.AppDataPath
import app.fds.tools.screen.Pictures
import app.fds.CageAccess
import app.fds.CageRuntime
import app.fds.Principals
import app.fds.core.cage.CageGate
import app.fds.core.cage.CageTarget
import app.fds.core.cage.Kind
import app.fds.core.cage.Lists
import app.fds.core.execution.RequestCoordinator
import app.fds.core.cage.CageGate.Verdict
import app.fds.core.cage.NotificationDelivery
import app.fds.core.cage.NotificationFrame
import app.fds.core.cage.Recipient
import app.fds.core.cage.RemoteMarks
import app.fds.core.cage.ToolEffects
import app.fds.Doer
import app.fds.RemoteCaller
import app.fds.tools.files.FsScope
import app.fds.tools.screen.ScreenPrivacy
import app.fds.tools.screen.FdsAccessibilityService

import app.fds.core.ai.Unified as RelayUnified
import app.fds.core.tool.ToolException as RelayToolException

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
import app.fds.ApprovalCard
import app.fds.FdsApp
import app.fds.HeldApprovals
import app.fds.SocialGuard
import app.fds.core.command.FdsCommand
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.ToolCall
import app.fds.core.tool.ToolException
import app.fds.tools.device.FdsScript
import app.fds.core.tool.ToolResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.util.UUID

/**
 * 配对连接的执行服务：已配对的外部 AI 发来操作 → 按它的权限决定放行或弹窗问你 → 走 FDS 原来的工具
 * （黑名单、银行页拦截等照常生效）→ 结果发回去。网络连接由 PairingHost / RelayV3Transport 负责，这里只执行。
 */
class RelayService : Service() {
    companion object {
        private const val CHANNEL = "fds_relay"
        private const val NOTE_ID = 4721
        /** 做一步最多留住手机这么久不睡。 */
        private const val STEP = 5 * 60_000L
        /** 代码里（import fds）写的命令，内容原样写入。检查和普通命令完全一样，外部 AI 直接用它也得不到更多。 */
        private const val SCRIPT = "fds script"

        // 通知跟着真实的连接状态走：没连上就不说「已就绪」
        private val READY: String get() {
            val s = app.fds.relay.pair.PairingHost.shown
            return if (s == "已连接") "配对连接已就绪" else "配对连接：$s"
        }

        fun refresh() { running?.setStatus(READY) }

        fun start(c: Context) {
            ContextCompat.startForegroundService(c, Intent(c, RelayService::class.java))
        }

        @Volatile private var running: RelayService? = null

        /** 只在服务真的在跑时停，避免打断刚发出的启动。 */
        fun stop(c: Context) {
            if (running != null) c.stopService(Intent(c, RelayService::class.java))
        }
    }

    override fun onCreate() {
        super.onCreate()
        app.fds.relay.pair.PairedTools.host = ::runPaired
        app.fds.relay.link.Devices.runner = ::runDevice
    }

    // 已配对连接：每个通行证一个独立队列和授权记录；通行证失效即作废
    private val paired = java.util.concurrent.ConcurrentHashMap<String, LegacyRelaySession>()
    private fun runPaired(lease: app.fds.relay.pair.PairingCore.Lease, tool: String, args: JsonObject,
                          done: (RelayReply) -> Unit) {
        paired.entries.removeIf { (id, s) -> if (id == lease.connectionId && !lease.live()) { s.revoke(); true } else false }
        if (!lease.live()) return done(RelayReply(false, "通行证已失效"))
        val sess = paired.getOrPut(lease.connectionId) { LegacyRelaySession() }
        val agent = app.fds.relay.pair.PairedTools.agentName(lease)
        sess.enqueue {
            var image: Pair<String, String>? = null
            val (ok, out) = try {
                if (!lease.live()) false to "通行证已失效"
                else LinkKeeper.awake(this, STEP) { RemoteCaller.run(agent) { handle(tool, args, sess, agent, Principals.externalId(lease.connectionId)) { image = it } } }
            } catch (e: Exception) { false to ("FDS 发生错误：" + (e.message ?: e.javaClass.simpleName).take(120)) }
            // 命令的输出本来就是文字，原样给；工具的结果是 JSON，要保证完整
            val text = if (tool == "fds_tools" || RelayLogic.command(tool, args) != null) RelayLogic.clip(out, 20000) else RelayLogic.deliver(out)
            done(RelayReply(ok, text, image?.first, image?.second))
        }
    }

    /** 另一台手机发来的一步。由它自己的线程调用，一步一步来；检查、弹窗、日志和外部 AI 完全相同。 */
    private fun runDevice(link: String, name: String, tool: String, args: JsonObject, stopped: () -> Boolean): app.fds.relay.link.LinkHost.Done {
        val lease = LegacyRelaySession(); var image: Pair<String, String>? = null
        val watch = Thread { try { while (lease.live()) { if (stopped()) { lease.revoke(); break }; Thread.sleep(150) } } catch (_: InterruptedException) { } }.apply { isDaemon = true; start() }
        return try {
            val (ok, out) = LinkKeeper.awake(this, STEP) { RemoteCaller.run(name) { handle(tool, args, lease, name, Principals.deviceId(link)) { image = it } } }
            val text = if (tool == "fds_tools" || RelayLogic.command(tool, args) != null) RelayLogic.clip(out, 20000) else RelayLogic.deliver(out)
            app.fds.relay.link.LinkHost.Done(ok, text, image?.first, image?.second, lease.marks.map { it.name }.toSet())
        } finally { watch.interrupt(); lease.revoke() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "AI 连接", NotificationManager.IMPORTANCE_LOW))
        startForeground(NOTE_ID, note(READY), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (!app.fds.relay.pair.PairingHost.wanted(this)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        running = this
        app.fds.relay.pair.PairingHost.resume(this); LinkKeeper.arm(this, app.fds.relay.pair.PairingHost.state == "已连接")
        return START_STICKY
    }

    override fun onDestroy() {
        if (app.fds.relay.pair.PairedTools.host != null) app.fds.relay.pair.PairedTools.host = null
        app.fds.relay.link.Devices.runner = null
        paired.values.forEach { it.revoke() }; paired.clear()
        app.fds.tools.screen.TouchShield.releaseForUser(this)
        if (running === this) running = null
        super.onDestroy()
    }

    private fun note(text: String): Notification {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        val pi = if (launch != null) PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE) else null
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("AI 连接")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    // 1.9.203：外部 AI 开始动你的手机时弹一条通知（安静 10 分钟后的第一个请求），不是你让的就去「外部 AI 连接」撤销它。
    @Volatile private var lastRemoteAt = 0L
    private fun announceRemote(agent: String, summary: String) {
        val now = System.currentTimeMillis()
        val quiet = now - lastRemoteAt > 10 * 60_000L
        lastRemoteAt = now
        if (!quiet) return
        try {
            val n = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle("$agent 正在使用本机")
                .setStyle(Notification.BigTextStyle().bigText("第一步：" + summary.take(80) +
                    "\n如非您授权，请在「智能体 → 外部 AI 连接」或「我的设备」中撤销，立即生效。"))
                .setContentText("第一步：" + summary.take(60))
                .setAutoCancel(true)
                .build()
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTE_ID + 1, n)
        } catch (e: Exception) { }
    }

    private fun setStatus(s: String) {
        try {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTE_ID, note(s))
        } catch (e: Exception) { }
    }

    private fun log(s: String) {
        try { (application as FdsApp).log.add("【AI 连接】" + s) } catch (e: Exception) { }
    }

    /** 把 FDS 的工具清单给 Claude 看（id、名字、一句话说明、参数）。 */
    private fun toolList(core: app.fds.FdsCore): String = RelayLogic.toolGuide(core.registry.descriptors()) +
        "\ntrust.request 补充：不写 level 时按时长生效，可加 minutes（10 到 720，默认 60）；apps、folders、repos 都是数组。删除仍逐项确认，支付、凭据始终不可用。\n"

    private fun requestTrustOnce(a: JsonObject, principal: String, agent: String, lease: LegacyRelaySession): Pair<Boolean, String> {
        fun list(k: String) = ((a[k] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            ?: emptyList()).filter { it.isNotEmpty() && it.length <= 200 && it.none(Char::isISOControl) }.take(20).toSet()
        // 写了 level 就是申请长期权限：和手机里的角色走同一套申请
        if (!(a["level"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank()) {
            setStatus("等您确认：长期权限申请")
            val r = try { app.fds.AccessRequest.run(this, principal, agent, lease, a) { lease.live() } } finally { setStatus(READY) }
            log("长期权限申请：$agent · " + if (r.granted) "已同意" else "未同意")
            return r.granted to r.note
        }
        val reason = ((a["reason"] as? JsonPrimitive)?.contentOrNull ?: "").filter { !it.isISOControl() }.take(200)
        val minutes = ((a["minutes"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 60).coerceIn(10, 720)
        val repos = list("repos").filter { RelayAllowlist(setOf(it), emptySet(), emptySet()).problem() == null }.toSet()
        val apps = list("apps").filter { Regex("[A-Za-z0-9_.]{3,120}").matches(it) && !app.fds.tools.screen.ScreenPrivacy.isMoneyApp(it) }.toSet()
        val folders = list("folders").filter { !it.contains("..") }.toSet()
        if (repos.isEmpty() && apps.isEmpty() && folders.isEmpty()) return false to "trust.request 至少要列出一个仓库、应用或目录"
        fun norm(k: Kind, v: Set<String>) = v.mapNotNull { CageTarget.normal(k, it) }.toSet()
        val scope = Lists(norm(Kind.APP, apps), norm(Kind.FOLDER, folders), norm(Kind.REPO, repos))
        val expectedGeneration = CageAccess.generation(principal)
        scope.apps.firstOrNull { it in CageAccess.declined(this) }?.let { return false to app.fds.core.cage.Declined.why(it, "trust.request") }
        if (scope.apps.size != apps.size || scope.repos.size != repos.size ||
            scope.folders.size != folders.size || !CageAccess.canRequest(this, principal, scope))
            return false to "这个范围不能申请：格式不对、与用户的禁令重叠，或该智能体已暂停、仅对话。不要申请解除禁令。"
        val h = if (minutes >= 60) "${minutes / 60} 小时" + (if (minutes % 60 > 0) " ${minutes % 60} 分钟" else "") else "$minutes 分钟"
        val body = "$h 内使用以下内容" + (if (reason.isNotBlank()) "\n用途：$reason" else "") +
            (if (repos.isNotEmpty()) "\n仓库：" + repos.joinToString("、") else "") +
            (if (apps.isNotEmpty()) "\n应用：" + apps.joinToString("、") else "") +
            (if (folders.isNotEmpty()) "\n目录：" + folders.joinToString("、") else "") +
            "\n范围内的操作不再逐步确认；删除仍需确认，支付和凭据始终禁止。信任级别不变，您设置的禁令仍然有效。可在权限管理中收回。"
        if (!lease.live()) return false to "连接已失效"
        setStatus("等您确认：权限申请")
        val c = (application as FdsApp).approver.let { it.askRelay(it.relaySpec(agent, "trust.request", body)) }
        setStatus(READY)
        if (c != 1 || !lease.live()) return false to "用户未同意这次权限申请。请逐步操作或问用户。"

        if (!CageAccess.grantTemp(this, principal, scope, minutes, expectedGeneration)) return false to "未能记下这次授权，请逐步操作或问用户。"
        log("已授予临时范围：$agent $h")
        return true to "已授予限时信任 $h。范围内的操作不再弹窗。"
    }

    /** 弹窗关掉后，等前台回到原来的应用再动手（不然读到的是 FDS 自己的弹窗）。 */
    private fun waitPopupGone() {
        val self = packageName
        val end = System.currentTimeMillis() + 2500
        Thread.sleep(250)
        while (System.currentTimeMillis() < end) {
            val pkg = try {
                app.fds.tools.screen.FdsAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString()
            } catch (e: Exception) { null }
            if (pkg != null && pkg != self) return
            Thread.sleep(150)
        }
    }

    /** 真正干活：（需要时）问你 → 走 FDS 原来的工具。返回 (成功没, 给 Claude 的文字)。 */
    private fun handle(tool: String, args: JsonObject, lease: LegacyRelaySession,
                       agent: String, principal: String, picture: (Pair<String, String>) -> Unit): Pair<Boolean, String> =
        // 它有自己的屏幕时，从第一道判断起看的就是那块屏幕上的应用，不是用户正在用的。每一步重新取：上一步可能刚打开或关掉
        SideScreen.within(principal) { handleHere(tool, args, lease, agent, principal, picture) }

    private fun handleHere(tool: String, args: JsonObject, lease: LegacyRelaySession,
                           agent: String, principal: String, picture: (Pair<String, String>) -> Unit): Pair<Boolean, String> {
        if (!lease.live()) return false to "连接已失效"
        val entered = android.os.SystemClock.elapsedRealtime()
        val app = application as FdsApp
        val core = app.core
        if (tool == "fds_tools") return true to toolList(core)
        // 命令层：一段 fds 命令翻译成几步，每一步都重新走这个函数，权限、弹窗、日志和撤回与直接调用相同
        (if (tool == SCRIPT) (args["command"] as? JsonPrimitive)?.contentOrNull.orEmpty() else RelayLogic.command(tool, args))?.let { text ->
            if (text.isBlank()) return true to FdsCommand.help()
            // 做到一半时用户改了权限，剩下的步骤不再接着做
            val began = CageAccess.generation(principal)
            val cmd = FdsCommand({ id, a ->
                if (CageAccess.generation(principal) != began) false to "用户刚改动了权限，这一步未执行。"
                else handle("fds_call", buildJsonObject { put("tool", id); put("args", a) }, lease, agent, principal, picture) })
            cmd.readOnly = tool == RelayLogic.READ_ONLY; cmd.exact = tool == SCRIPT
            cmd.peek = FdsCommand.Port { id, a ->
                val t = core.registry.get(id)
                if (t == null || SideScreen.within(principal) { CageRuntime.decide(this, principal, lease, t.descriptor, a) }.verdict != Verdict.DIRECT) false to ""
                else handle("fds_call", buildJsonObject { put("tool", id); put("args", a) }, lease, agent, principal, picture)
            }
            cmd.apps = { name -> RelayLogic.matchApps(launcherApps(), name, ScreenPrivacy::isProtected) }
            return cmd.run(text)
        }
        val r = RelayLogic.map(tool, args) { RelayLogic.pickPackage(launcherApps(), it) }
        val raw = r.mapped ?: return false to (r.error ?: "参数不对")
        // 一次性申请权限：AI 列出本次任务要用的资源和时长，用户点一次即可（本身始终弹窗，不受信任放行）
        if (raw.toolId == "trust.request") return requestTrustOnce(raw.args, principal, agent, lease)
        val held = HeldApprovals.requests
        if (raw.toolId == "approval.result") {
            val id = (raw.args["id"] as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull() ?: return false to "approval.result 要写请求编号 id"
            // 那一步是另一次做的，里面有什么这里不知道
            return held.result(principal, id, 40_000).also { lease.marks += RemoteMarks.ALL }
        }
        val prefs = getSharedPreferences("fds_prefs", MODE_PRIVATE)
        DevTask.retired(raw.toolId, raw.args)?.let { return false to it }
        val m0 = raw
        // 1.9.59：统一工具（file.* / memory）在连接里也能用，改写成原来的工具再走审批
        var m1 = m0
        if (m0.toolId in RelayUnified.IDS) {
            try {
                RelayUnified.route(m0.toolId, m0.args)?.let { m1 = RelayLogic.Mapped(it.first, it.second) }
            } catch (e: RelayToolException) {
                return false to ("参数不对：" + e.message)
            }
        }
        try { AppDataPath.reroute(m1.toolId, m1.args)?.let { m1 = RelayLogic.Mapped(it.first, it.second) } }
            catch (e: RelayToolException) { return false to ("参数不对：" + e.message) }
        val mapped = RelayLogic.fitTimeout(m1)
        val after = if (lease.notificationSensitive) NotificationDelivery.after(mapped.toolId, mapped.args, NotificationDelivery.keyboardOpen())
            else NotificationDelivery.After.DIRECT
        if (after == NotificationDelivery.After.DENY)
            return false to "这次连接读过通知或个人信息，${mapped.toolId} 的内容过长无法让用户看全，或不能在此时使用。不要换路重试，把已知结果告诉用户。"
        val carry = after == NotificationDelivery.After.ASK
        val fdsTool = core.registry.get(mapped.toolId)?.takeIf { !core.registry.pluginOnly(mapped.toolId) }
            ?: return false to "没有该工具：${mapped.toolId}（可用 fds_tools 查询）"
        val d = fdsTool.descriptor
        val described = try { CageRuntime.calledBy(principal, lease) { fdsTool.describeAction(mapped.args) } } catch (e: Exception) { mapped.toolId }
        // 参数里可能带着通知内容时，日志和通知栏只写工具名；确认弹窗里仍显示完整内容
        val summary = if (carry) mapped.toolId else described
        if (!lease.publish { announceRemote(agent, summary) }) return false to "连接已失效"
        log("请求 ${mapped.toolId} → $summary")
        val decision = CageRuntime.decide(this, principal, lease, d, mapped.args)
        if (decision.verdict == Verdict.DENY) {
            log("拒绝：${mapped.toolId}（${decision.reason.take(120)}）")
            return false to decision.reason
        }
        val generation = decision.generation
        if (app.approver.socialBlocked(mapped.toolId, described)) {
            log("拦下（用户的社交账号）：$summary")
            return false to SocialGuard.WHY
        }
        fun active() = lease.live() && generation == CageAccess.generation(principal)
        val needAsk = carry || decision.verdict == Verdict.ASK
        val key = mapped.toolId + mapped.args
        held.same(principal, key)?.let { prior ->
            // 同样的操作还在等用户、正在做，或做完了还没告诉它：给出那一次的情况，不再弹一次，也不做第二遍
            if (needAsk || prior.state != HeldRequests.State.WAITING) return held.result(principal, prior.id, 0)
            held.withdraw(prior.id); HeldApprovals.cancel(this, prior.id)
        }

        fun perform(forTask: Boolean, picture: (Pair<String, String>) -> Unit): Pair<Boolean, String> {
            if (!lease.live()) return false to "连接已失效"
            val requestId = UUID.randomUUID().toString()
            if (!active()) return false to "授权已失效"
            val delivery = NotificationDelivery.Guard(this, principal,
                Recipient.EXTERNAL_AGENT, null) { lease.live() && active() }
            val deliveryBefore = delivery.before(mapped.toolId, mapped.args)
            val first = core.coordinator.submitLegacyRelay(ToolCall(requestId, mapped.toolId, mapped.args),
                subject = RequestCoordinator.Subject(principal, lease, decision)) { active() }
            val res = if (first is ToolResult.PendingApproval) {
                // 没问过用户，而 Core 说要问：权限或前台应用在这期间变了，不能替用户同意
                if (!active() || (decision.verdict == Verdict.DIRECT && !needAsk)) core.coordinator.deny(requestId)
                else if (forTask) core.coordinator.approveForTask(requestId) else core.coordinator.approve(requestId)
            } else first
            if (!lease.live()) return false to "连接已失效"
            if (!active()) return false to "授权已失效"
            return when (res) {
                is ToolResult.Success -> {
                    FdsScript.take(res.data)?.takeIf { mapped.toolId == "code.exec" }?.let { job ->
                        // 代码里的每一步重新走 handle：各自判断、各自弹窗。中转站一次最多等 110 秒
                        val left = (100_000 - (android.os.SystemClock.elapsedRealtime() - entered)).coerceAtLeast(20_000)
                        fun step(tool: String, a: JsonObject): Pair<Boolean, String> { val r = handle(tool, a, lease, agent, principal, picture)
                            return if (lease.notificationSensitive) false to "读到了通知或个人信息，不能交给代码处理。直接用 fds 命令看。" else r }
                        return try { true to Doer.run(principal) { FdsScript.run(this, job, left, object : FdsScript.Host {
                            override fun command(text: String) = step(SCRIPT, buildJsonObject { put("command", text) })
                            override fun tool(id: String, args: JsonObject) = step("fds_call", buildJsonObject { put("tool", id); put("args", args) })
                            override fun stopped() = !active()
                        }) }.toString() } catch (e: ToolException) { false to e.message.orEmpty() }
                    }
                    log("完成：$summary")
                    val filtered = delivery.filter(mapped.toolId, mapped.args, res.data, deliveryBefore)
                    if (delivery.sensitive) lease.noteNotification()
                    if (filtered === res.data) lease.marks += NotificationDelivery.marks(mapped.toolId, mapped.args, res.data, true)
                    // 只记在手机本地，方便排查不同机型的误拦；不返回给外部 AI
                    if (filtered !== res.data && mapped.toolId.startsWith("screen."))
                        log("画面可能含通知，未交给 AI：" + NotificationFrame.why.take(300))
                    // 只有原样交付的结果才取得到图；被扣留的取不到
                    Pictures.take(filtered)?.let(picture)
                    true to filtered.toString()
                }
                is ToolResult.Failure -> {
                    log("未成功：$summary（" + res.code + "）")
                    lease.marks += NotificationDelivery.marks(mapped.toolId, mapped.args, null, false)
                    val hint = if (res.code == ErrorCodes.CAPABILITY_UNAVAILABLE)
                        "。请让用户在 FDS 里打开对应的开关（如系统设置、剪贴板、通知、截图识字、Shizuku），或确认无障碍服务开着。是哪一项、什么时候断的、为什么，用 fds status 看。" else ""
                    false to ("未成功（" + res.code + "）：" + res.message + hint)
                }
                is ToolResult.Denied -> false to if (needAsk) "用户已拒绝。" else "权限或前台应用刚变化，这一步未执行，请重新提交。"
                is ToolResult.PendingApproval -> false to "还在等确认。"
            }
        }
        /** 用户同意后、执行前再核对一次权限。返回空 = 可以执行。 */
        fun changed(): String? = CageRuntime.settle(decision, 2_500, { CageRuntime.appName(this, it) }) { CageRuntime.decide(this, principal, lease, d, mapped.args) }

        var forTask = false
        if (needAsk) {
            if (!lease.live()) return false to "连接已失效"
            setStatus("等您确认：$summary")
            fun card(more: String = "") = if (carry) app.approver.relaySpec(agent, mapped.toolId, NotificationDelivery.carryText(described, mapped.args),
                NotificationDelivery.releaseLabel("本次连接"))
            else app.approver.relaySpec(agent, mapped.toolId,
                summary + (if (decision.note.isEmpty()) "" else "\n" + decision.note) + more + if (decision.grants.isEmpty()) "\n这类操作每次都需确认。" else "",
                if (decision.grants.isEmpty()) "" else "本次连接不再询问",
                if (decision.grants.isEmpty()) "" else "勾选后放行：" + CageGate.describe(decision.grants, mapped.toolId) { CageRuntime.appName(this, it) })
            val keep = !carry && HeldRequests.allowed(ToolEffects.of(mapped.toolId) { ToolEffects.arg(mapped.toolId, mapped.args, it) })
            val seen = if (keep) FsScope.on(principal) { HeldStamp.of(this, mapped.toolId, mapped.args) } else null
            val askedAt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date())
            val c = app.approver.askRelay(card())
            setStatus(READY)
            if (!lease.live()) return false to "连接已失效"
            if (c == ApprovalCard.UNANSWERED) {
                val item = if (seen == null || !active() || !HeldApprovals.canShow(this)) null else
                    held.add(principal, key, card("\n于 $askedAt 提出，当时未响应。"), { active() }) { choice -> RemoteCaller.run(agent) { SideScreen.within(principal) {
                        // 等的时间长，看到的内容和要执行的必须还是同一份
                        val same = (try { CageRuntime.calledBy(principal, lease) { fdsTool.describeAction(mapped.args) } } catch (e: Exception) { mapped.toolId }) == described &&
                            FsScope.on(principal) { HeldStamp.of(this, mapped.toolId, mapped.args) } == seen
                        val why = if (!active()) "授权已失效" else if (!same) "等待期间内容有变化" else changed()
                        if (why != null) { log("同意后未执行：$why"); false to "用户已同意，但未执行：$why。请核对后重新提交。" }
                        else perform(choice == ApprovalCard.ALLOW_CHECKED) { }.let { (ok, text) -> ok to RelayLogic.deliver(text) }
                    } } }
                if (item == null) { log("用户未回应，未执行：$summary"); return false to HeldRequests.SILENT }
                HeldApprovals.post(this, item)
                log("用户未回应，已保留在通知栏（#${item.id}）：$summary")
                return false to HeldRequests.waiting(item.id)
            }
            if (c !in 0..2) return false to "无效的授权决定"
            if (c == 0) {
                log("用户已拒绝：$summary")
                return false to HeldRequests.REFUSED
            }

            if (c == 2 && !carry) forTask = true
            waitPopupGone()
            val drift = changed()
            if (drift != null || !active()) {
                log("同意后未执行：" + (drift ?: "授权范围变化"))
                return false to "这一步未执行：" + (drift ?: "授权范围刚变化") + "。请先看屏幕，再重新提交。"
            }
            if (c == 2 && carry) lease.releaseNotification()
        }
        return perform(forTask, picture)
    }

    /** 手机上能打开的应用：(显示名, 包名)。 */
    private fun launcherApps(): List<Pair<String, String>> {
        val pm = packageManager
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return try {
            pm.queryIntentActivities(i, 0).map { it.loadLabel(pm).toString() to it.activityInfo.packageName }.distinctBy { it.second }
        } catch (e: Exception) { emptyList() }
    }
}
