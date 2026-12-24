package app.fds.relay

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.text.InputType
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.Instant

/**
 * Local-only experimental management screen. Never accepts intent extras,
 * remote approvals, or externally supplied authentication results. Opening this
 * screen alone grants nothing. Network pairing and execution remain disconnected.
 */
class LocalSecurityActivity : Activity() {
    private class Attempt(val started: Long, val requestCode: Int, val cancel: CancellationSignal,
                          val title: String, val subtitle: String, val maxAge: Long,
                          val approve: () -> String, val discard: () -> Unit,
                          val cancelOnStop: Boolean = false)
    private var attempt: Attempt? = null
    private var nextRequest = 1000
    private lateinit var body: LinearLayout
    private var status = ""
    private class SnapshotPick(val session: LocalSecuritySessions.Session,
                               val ticket: LocalSnapshotImportReview.Ticket,
                               val requestCode: Int, var waitingForPicker: Boolean = true)
    private var snapshotPick: SnapshotPick? = null
    private var resumed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep the device-test harness out of production navigation, even via explicit intents.
        if (!app.fds.BuildConfig.DEBUG) { finish(); return }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (Build.VERSION.SDK_INT >= 31) {
            try { window.setHideOverlayWindows(true) }
            catch (_: Exception) { finish(); return }
        }
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (20 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
            filterTouchesWhenObscured = true
        }
        setContentView(ScrollView(this).apply { addView(body) })
        render()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (::body.isInitialized) render()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val blocked = MotionEvent.FLAG_WINDOW_IS_OBSCURED or
            MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
        if (event.flags and blocked != 0) return true
        return super.dispatchTouchEvent(event)
    }

    private fun line(value: String, size: Float = 16f) {
        body.addView(TextView(this).apply {
            text = value
            textSize = size
            setPadding(0, 8, 0, 8)
        })
    }

    private fun action(label: String, enabled: Boolean = true, run: () -> Unit) {
        body.addView(Button(this).apply {
            text = label
            isEnabled = enabled
            filterTouchesWhenObscured = true
            setOnClickListener { run() }
        })
    }

    private fun render() {
        body.removeAllViews()
        snapshotPick?.let {
            if (LocalSecuritySessions.current() !== it.session ||
                !it.session.state.snapshotImport.active(it.ticket)) cancelSnapshotPick()
        }
        line("本地安全控制中心 · 实验", 23f)
        line("仅管理独立实验授权域。现有 MCP 连接不受影响。当前版本仅支持本地审核已证明的实验配对，不开放网络配对或真实设备工具执行。")
        if (status.isNotEmpty()) line(status)
        val session = LocalSecuritySessions.current()
        if (session == null) {
            line("当前没有实验授权域。")
            action("系统验证后启动空授权域", attempt == null) { beginAuthentication() }
        } else {
            line("设备公钥 SHA-256 指纹")
            line(session.fingerprint, 13f)
            line("本地只读内容快照（实验）", 19f)
            line("仅在本授权域内保存已明确选定的内容副本；移除后不能继续读取。不开放路径访问。", 13f)
            renderSnapshotImport(session)
            for ((id, size) in session.state.snapshots.inventoryLocally()) {
                line("快照 ID：$id · $size 字节", 13f)
                action("移除此快照") {
                    if (LocalSecuritySessions.current() === session)
                        session.state.snapshots.removeLocally(id)
                    render()
                }
            }
            val grants = session.state.grants.listLocally()
            line("有效授权：${grants.size}")
            for (g in grants) {
                line("客户端指纹：${g.fingerprint}\n授权：${g.id.take(12)}\n父授权：${g.parentId?.take(12) ?: "无"}\n工具：${g.tools.sorted().joinToString(", ")}\n屏幕资源：${g.packages.sorted().joinToString(", ")}\n只读快照：${g.snapshotIds.sorted().joinToString(", ").ifEmpty { "无" }}\n跨应用Python摘要资源：${g.pythonDigestIds.sorted().joinToString(", ").ifEmpty { "无" }}\n到期：${Instant.ofEpochSecond(g.expiresAt)}", 13f)
                action("撤销此授权及其子授权") {
                    if (LocalSecuritySessions.current() === session)
                        session.state.grants.revokeLocally(g.id)
                    render()
                }
            }
            val proved = session.state.pairing.provedLocally()
            line("已证明待确认配对：${proved.size}")
            for (challenge in proved) {
                line("请求：${challenge.id}\n客户端指纹：${challenge.clientFingerprint}\n父授权：${challenge.parentGrantId ?: "无（根授权）"}\n工具：${challenge.tools.sorted().joinToString(", ")}\n屏幕资源：${challenge.resources.screenPackages().sorted().joinToString(", ").ifEmpty { "无" }}\n只读快照：${challenge.resources.snapshotIds().sorted().joinToString(", ").ifEmpty { "无" }}\n跨应用Python摘要资源：${challenge.resources.pythonDigestIds().sorted().joinToString(", ").ifEmpty { "无" }}\n配对截止：${Instant.ofEpochSecond(challenge.expiresAt)}\n授权截止：${Instant.ofEpochSecond(challenge.grantExpiresAt)}", 13f)
                if (challenge.resources.pythonDigestIds().isNotEmpty())
                    line("实验用途：指定内容字节将交给独立 Python 测试应用 app.fds.android.pythonworker 计算摘要。对方可能保留已收到的内容；撤销不能收回已交付数据。", 13f)
                line("从客户端本地或另一独立可信渠道核对完整指纹。不要复制本页或中转站给出的指纹。", 13f)
                val fingerprint = field("独立核对的 64 位十六进制指纹")
                val parent = if (challenge.parentGrantId != null) {
                    line("确认父授权的完整 ID；不确定则拒绝。", 13f)
                    field("独立确认的父授权 ID")
                } else null
                action("系统验证并批准此实验配对", attempt == null && snapshotPick == null && Build.VERSION.SDK_INT >= 30) {
                    beginPairingAuthentication(session, challenge, fingerprint.text.toString(),
                        parent?.text?.toString())
                }
                action("拒绝此配对") {
                    if (LocalSecuritySessions.current() === session)
                        session.state.pairing.denyLocally(challenge.id)
                    render()
                }
            }
            if (Build.VERSION.SDK_INT < 30 && proved.isNotEmpty())
                line("此版本的配对批准暂只支持 Android 11 及以上。", 13f)
            action("取消所有待确认配对") {
                if (LocalSecuritySessions.current() === session) session.state.pairing.cancelAllLocally()
                cancelAttempt()
                render()
            }
        }
        if (session != null) renderOAuth(session)
        action("紧急停止实验授权域") {
            LocalSecuritySessions.stopLocally()
            cancelSnapshotPick()
            cancelAttempt()
            status = "实验授权域已关闭；旧授权不可恢复。"
            render()
        }
        action("刷新") { render() }
        action("返回") { finish() }
    }

    private fun renderSnapshotImport(session: LocalSecuritySessions.Session) {
        val pick = snapshotPick
        if (pick == null) {
            action("选择一个文件并导入只读快照（最大 256 KiB）", attempt == null) {
                beginSnapshotPick(session)
            }
            return
        }
        if (pick.session !== session) return
        val preview = session.state.snapshotImport.preview(pick.ticket)
        if (preview == null) {
            line(if (pick.waitingForPicker) "等待系统文件选择。" else "正在有界读取所选文件。", 13f)
        } else {
            line("所选内容：${preview.size} 字节\nSHA-256：${preview.sha256}\n确认后仅保存在当前实验授权域，不会自动授予客户端读取权。", 13f)
            action("确认导入所选内容") {
                if (!resumed || isFinishing || isDestroyed || snapshotPick !== pick ||
                    LocalSecuritySessions.current() !== session) return@action
                val id = session.state.snapshotImport.confirm(pick.ticket, preview)
                cancelSnapshotPick()
                status = if (id == null) "导入已过期、已取消或超出额度。" else "已导入快照；尚未授予读取权限。"
                render()
            }
        }
        action("取消本次快照导入") {
            cancelSnapshotPick()
            status = "已取消导入。"
            render()
        }
    }

    private fun beginSnapshotPick(session: LocalSecuritySessions.Session) {
        if (!resumed || attempt != null || snapshotPick != null ||
            LocalSecuritySessions.current() !== session) return
        val ticket = session.state.snapshotImport.begin() ?: return
        val code = SnapshotDocumentPicker.allocateRequestCode()
        if (code == null) {
            session.state.snapshotImport.cancel(ticket)
            status = "本次进程的文件选择次数已用完。"
            render()
            return
        }
        val pick = SnapshotPick(session, ticket, code)
        snapshotPick = pick
        val owner = java.lang.ref.WeakReference(this)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            owner.get()?.let { activity ->
                if (activity.snapshotPick === pick) {
                    activity.cancelSnapshotPick()
                    activity.status = "本次导入已过期。"
                    if (!activity.isFinishing && !activity.isDestroyed) activity.render()
                }
            }
        }, 120_000L)
        try {
            startActivityForResult(SnapshotDocumentPicker.intent(), pick.requestCode)
        } catch (_: Exception) {
            cancelSnapshotPick()
            status = "系统文件选择器不可用。"
        }
        render()
    }

    private fun handleSnapshotResult(pick: SnapshotPick, resultCode: Int, data: android.content.Intent?) {
        if (snapshotPick !== pick || !pick.waitingForPicker) return
        pick.waitingForPicker = false
        if (resultCode != RESULT_OK || isFinishing || isDestroyed ||
            LocalSecuritySessions.current() !== pick.session ||
            !pick.session.state.snapshotImport.active(pick.ticket)) {
            cancelSnapshotPick()
            render()
            return
        }
        val uri = SnapshotDocumentPicker.selectedUri(this, data)
        if (uri == null) {
            cancelSnapshotPick()
            status = "未取得单个可读文档，未导入。"
            render()
            return
        }
        val owner = java.lang.ref.WeakReference(this)
        val accepted = SnapshotDocumentPicker.read(applicationContext, uri,
            { pick.session.state.snapshotImport.active(pick.ticket) }) { bytes ->
            val activity = owner.get()
            if (activity != null && !activity.isFinishing && !activity.isDestroyed &&
                activity.snapshotPick === pick && LocalSecuritySessions.current() === pick.session) {
                val preview = bytes?.let { pick.session.state.snapshotImport.stage(pick.ticket, it) }
                if (preview == null) {
                    activity.cancelSnapshotPick()
                    activity.status = "读取失败、内容为空、超出 256 KiB 或导入已过期。"
                }
                activity.render()
            } else pick.session.state.snapshotImport.cancel(pick.ticket)
        }
        if (!accepted) {
            cancelSnapshotPick()
            status = "缺少有效的系统文档读取授权，或已有读取正在运行；未导入。"
        }
        render()
    }

    private fun cancelSnapshotPick() {
        val old = snapshotPick
        snapshotPick = null
        old?.let { it.session.state.snapshotImport.cancel(it.ticket) }
    }

    private fun renderOAuth(session: LocalSecuritySessions.Session) {
        line("OAuth 测试授权", 19f)
        val gate = session.state.oauthProbeLocally()
        if (gate == null) {
            line("尚未配置实验客户端。网络入口仍关闭。", 13f)
            return
        }
        line("仅 fds:probe，不允许任何设备工具；Bearer 令牌不提供持钥证明。", 13f)
        for (review in gate.reviewsLocally()) {
            val r = review.request
            line("客户端 ID：${r.clientId}\n回调地址：${r.redirectUri}\n目标资源：${r.resource}\n权限：${r.scope}\nPKCE：${r.method}", 13f)
            line("仅在你确实从预配置客户端发起此次请求时批准；客户端 ID 不代表持钥证明。", 13f)
            action("系统验证并批准 OAuth 测试", attempt == null && snapshotPick == null && Build.VERSION.SDK_INT >= 30) {
                beginOAuthAuthentication(session, gate, review)
            }
            action("拒绝 OAuth 请求") {
                if (LocalSecuritySessions.current() === session) gate.denyLocally(review.id)
                render()
            }
        }
        action("取消所有待处理 OAuth 请求") {
            if (LocalSecuritySessions.current() === session) gate.cancelPendingLocally()
            cancelAttempt()
            render()
        }
    }

    private fun beginOAuthAuthentication(session: LocalSecuritySessions.Session,
        gate: LocalOAuthGate, review: LocalOAuthGate.Review) {
        if (attempt != null || snapshotPick != null || Build.VERSION.SDK_INT < 30 ||
            LocalSecuritySessions.current() !== session || session.state.oauthProbeLocally() !== gate) return
        val kg = secureDevice() ?: return
        if (nextRequest >= 65000) { finish(); return }
        val ticket = gate.prepareReviewLocally(review)
        if (ticket == null) {
            status = "OAuth 请求已失效或审核正在进行。"
            render()
            return
        }
        val a = Attempt(SystemClock.elapsedRealtime(), nextRequest++, CancellationSignal(),
            "批准 FDS OAuth 测试", review.request.clientId + " · fds:probe", 60_000L,
            approve = {
                if (LocalSecuritySessions.current() !== session ||
                    session.state.oauthProbeLocally() !== gate) "授权域已关闭，未批准。"
                else if (gate.approveForDeliveryLocally(ticket))
                    "测试审核已批准；未开放真实设备权限。"
                else "OAuth 审核已失效，未批准。"
            },
            discard = { gate.cancelReviewLocally(ticket) }, cancelOnStop = true)
        authenticate(a, kg)
    }

    private fun field(hintText: String): EditText = EditText(this).apply {
        hint = hintText
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        filters = arrayOf(android.text.InputFilter.LengthFilter(64))
        setSingleLine(true)
        importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
        filterTouchesWhenObscured = true
        body.addView(this)
    }

    private fun secureDevice(): KeyguardManager? {
        val kg = getSystemService(KeyguardManager::class.java)
        if (kg == null || !kg.isDeviceSecure) {
            status = "请先在系统设置中启用安全锁屏。"
            render()
            return null
        }
        return kg
    }

    private fun beginPairingAuthentication(session: LocalSecuritySessions.Session,
        challenge: LocalPairingGate.Challenge, fingerprint: String, parent: String?) {
        if (attempt != null || snapshotPick != null || Build.VERSION.SDK_INT < 30 ||
            LocalSecuritySessions.current() !== session) return
        val kg = secureDevice() ?: return
        if (!Regex("[a-f0-9]{64}").matches(fingerprint) ||
            (parent != null && !Regex("[a-f0-9]{64}").matches(parent))) {
            status = "请独立核对并输入完整小写十六进制指纹及父授权 ID。"
            render()
            return
        }
        if (nextRequest >= 65000) { finish(); return }
        if (!session.state.snapshots.inventoryLocally().keys.containsAll(challenge.resources.snapshotIds() + challenge.resources.pythonDigestIds())) {
            status = "请求的快照不存在或已移除，未批准。"
            session.state.pairing.denyLocally(challenge.id)
            render()
            return
        }
        val ticket = session.state.pairing.prepareReviewLocally(challenge, fingerprint, parent)
        if (ticket == null) {
            status = "配对审核无效、已过期或与核对内容不一致。未授予权限。"
            render()
            return
        }
        val a = Attempt(SystemClock.elapsedRealtime(), nextRequest++, CancellationSignal(),
            "批准 FDS 实验配对", "客户端 ${challenge.clientFingerprint.take(12)} · ${challenge.tools.size} 项工具", 60_000L,
            approve = {
                if (LocalSecuritySessions.current() !== session) "授权域已关闭，未批准。"
                else if (!session.state.snapshots.inventoryLocally().keys.containsAll(challenge.resources.snapshotIds() + challenge.resources.pythonDigestIds())) {
                    session.state.pairing.cancelReviewLocally(ticket)
                    "快照已移除，未批准。"
                }
                else if (session.state.pairing.completeAfterSystemAuthenticationLocally(ticket) != null)
                    "实验配对已批准；网络及真实工具执行仍未开放。"
                else "配对已取消、过期或授权链失效，未批准。"
            },
            discard = { session.state.pairing.cancelReviewLocally(ticket) }, cancelOnStop = true)
        authenticate(a, kg)
    }

    private fun beginAuthentication() {
        if (attempt != null || LocalSecuritySessions.current() != null) return
        val kg = secureDevice() ?: return
        if (nextRequest >= 65000) { finish(); return }
        val ticket = LocalSecuritySessions.beginLocally() ?: run {
            status = "已有实验授权域或身份验证正在进行。"
            render()
            return
        }
        val a = Attempt(SystemClock.elapsedRealtime(), nextRequest++, CancellationSignal(),
            "启动 FDS 空授权域", "不会批准客户端或设备操作", 120_000L,
            approve = {
                if (LocalSecuritySessions.startEmptyLocally(ticket) != null)
                    "已启动空授权域；尚未授予任何客户端权限。"
                else "验证请求已取消，未启动。"
            }, discard = { LocalSecuritySessions.cancelLocally(ticket) })
        authenticate(a, kg)
    }

    private fun authenticate(a: Attempt, kg: KeyguardManager) {
        attempt = a
        status = "等待系统身份验证。"
        render()
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                BiometricPrompt.Builder(this)
                    .setTitle(a.title)
                    .setSubtitle(a.subtitle)
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or
                        BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .build()
                    .authenticate(a.cancel, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                            complete(a, true)
                        }
                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                            complete(a, false)
                        }
                    })
            } else {
                @Suppress("DEPRECATION")
                val intent = kg.createConfirmDeviceCredentialIntent(a.title, a.subtitle)
                if (intent == null) complete(a, false)
                else {
                    @Suppress("DEPRECATION")
                    startActivityForResult(intent, a.requestCode)
                }
            }
        } catch (_: Exception) { complete(a, false) }
    }

    @Deprecated("Compatibility path for Android 10 device credential confirmation")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val pick = snapshotPick
        if (pick != null && pick.requestCode == requestCode) {
            handleSnapshotResult(pick, resultCode, data)
            return
        }
        val a = attempt ?: return
        if (a.requestCode == requestCode) complete(a, resultCode == RESULT_OK)
    }

    private fun complete(a: Attempt, success: Boolean) {
        if (attempt !== a || isFinishing || isDestroyed) return
        attempt = null
        val age = SystemClock.elapsedRealtime() - a.started
        status = if (success && age in 0..a.maxAge) {
            try { a.approve() }
            catch (_: Exception) {
                a.discard()
                "安全状态验证失败，未批准。"
            }
        } else {
            a.discard()
            "身份验证未完成或已过期，未批准。"
        }
        render()
    }

    private fun cancelAttempt() {
        val old = attempt
        attempt = null
        old?.let { it.discard(); it.cancel.cancel() }
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onStop() {
        if (snapshotPick?.waitingForPicker == false) cancelSnapshotPick()
        if (attempt?.cancelOnStop == true) cancelAttempt()
        super.onStop()
    }

    override fun onDestroy() {
        cancelSnapshotPick()
        cancelAttempt()
        super.onDestroy()
    }
}
