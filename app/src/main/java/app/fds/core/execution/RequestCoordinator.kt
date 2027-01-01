package app.fds.core.execution

import app.fds.core.cage.CageGate.Decision as CageDecision
import app.fds.core.cage.CageGate.Verdict
import app.fds.core.policy.PolicyDecision
import app.fds.core.policy.PolicyEngine
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.Capability
import app.fds.update.confirmationGate
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolCall
import app.fds.core.tool.ToolException
import app.fds.core.tool.ToolRegistry
import app.fds.core.tool.ToolResult
import app.fds.core.tool.SchemaValidator

/** Minimal audit record. By design it has no field for arguments or results. */
data class AuditEvent(
    val timestampMs: Long,
    val requestId: String,
    val toolId: String,
    val outcome: String
)

interface AuditSink {
    fun record(event: AuditEvent)
}

class InMemoryAuditSink : AuditSink {
    private val items = ArrayDeque<AuditEvent>()

    @Synchronized
    override fun record(event: AuditEvent) {
        items.addLast(event)
        while (items.size > 1000) items.removeFirst()
    }

    @Synchronized
    fun events(): List<AuditEvent> = items.toList()
}

/**
 * Request lifecycle: validate -> policy -> (approval) -> execute -> result + audit.
 * Every call passes through here; tools are never invoked any other way.
 *
 * Notes:
 * - A requestId is idempotent: resubmitting it returns the first outcome and never runs
 *   the tool again, and cannot change the arguments of a call that is waiting for approval.
 * - Approval is bound to the stored call. approve() takes only a requestId, so a request
 *   cannot carry its own "approved" flag.
 * - Each tool runs on a worker thread with a timeout (twice its declared time, at least 30 s), so a stuck tool cannot hang the task.
 * - Results are kept in memory without a size limit (to be bounded later).
 */
class RequestCoordinator(
    private val registry: ToolRegistry,
    private val policy: PolicyEngine,
    private val audit: AuditSink,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val maxArgumentChars: Int = 65536,
    /** 1.9.125：硬禁令（工具 id、参数、工具）→ 拒绝理由。提交时、批准后、执行前一刻各查一次，批准不能放宽。 */
    private val hard: ((String, kotlinx.serialization.json.JsonObject, Tool) -> String?)? = null,
    /** 1.9.125：执行前的强制条件（备份等）→ 拒绝理由。以前是 beforeRun，出错被吞掉、工具照样执行。 */
    private val guard: ((String, kotlinx.serialization.json.JsonObject) -> String?)? = null
) {
    /** FDS-Cage：按主体判断直接、询问、拒绝。为空时（单元测试）只用原有规则。正式实例一律由 FdsCore.newCoordinator 创建。 */
    @Volatile internal var cage: Cage? = null
    /** 主体由可信入口带入（本地角色快照、已配对连接），不接受工具参数或模型自报。 */
    internal data class Subject(val id: String, val holder: Any, val expected: CageDecision? = null)
    internal interface Cage {
        fun decide(subject: Subject, call: ToolCall, tool: Tool): CageDecision
        fun allowTask(subject: Subject, decision: CageDecision)
        /** 在执行线程上包住工具，带着这个主体的应用范围。 */
        fun <T> run(subject: Subject, tool: Tool, apps: Set<String>, block: () -> T): T
        /** 硬禁令也要知道是谁在操作：选过级别的主体不再叠加旧的应用白名单。 */
        fun <T> within(subject: Subject, block: () -> T): T
    }
    private fun subjectOf(a: (() -> Boolean)?): Subject? = when (a) {
        is RoleAdmission -> Subject(app.fds.Principals.localId(a.role.roleId), a.role)
        is RelayAdmission -> a.subject
        else -> null
    }
    private fun verdict(a: (() -> Boolean)?, call: ToolCall, tool: Tool): CageDecision? {
        val c = cage ?: return null
        val s = subjectOf(a) ?: return null
        return try { c.decide(s, call, tool) } catch (_: Exception) { CageDecision(Verdict.DENY, "权限判断出错，为了安全先不执行。") }
    }

    /** 按这个角色的权限判断一次，不执行、不留记录。没有接上权限核心时一律拒绝。 */
    internal fun preview(toolId: String, role: app.fds.Principals.LocalPin): CageDecision {
        val tool = registry.get(toolId); val c = cage
        if (tool == null || c == null || !role.live()) return CageDecision(Verdict.DENY, "权限不可用")
        return try { c.decide(Subject(app.fds.Principals.localId(role.roleId), role), ToolCall("preview", toolId, kotlinx.serialization.json.JsonObject(emptyMap())), tool) } catch (_: Exception) { CageDecision(Verdict.DENY, "权限判断出错") }
    }
    /** 在这个角色的范围里判断应用是否受保护。 */
    internal fun <T> asRole(role: app.fds.Principals.LocalPin, block: () -> T): T = cage?.within(Subject(app.fds.Principals.localId(role.roleId), role), block) ?: block()

    // 1.9.26：锁只保护这几个表的读写，工具真正执行在锁外（以前一个工具慢，审批/拒绝/别的调用都被挡住）。
    private val lock = Any()
    // Result ownership is the exact trusted role pin, not a model-supplied request ID.
    private data class CachedResult(val result: ToolResult, val role: app.fds.Principals.LocalPin?)
    private val results = object : LinkedHashMap<String, CachedResult>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedResult>?) = size > 500
    }
    private val inFlightRoles = HashMap<String, app.fds.Principals.LocalPin>()
    // Capture once, before policy checks. A reviewer's thread is not the submitting agent.
    // Origin records provenance only. Authorization still has to be live on every resume.
    /** Phone-minted, immutable provenance for a single verified external request.
     * No bearer, no reference to a local agent's task, no authorization by metadata alone. */
    internal class RequestContext(
        val connectionId: String, val clientId: String, val resource: String,
        val generation: Long, val requestId: String, val toolId: String, val argumentHash: String
    ) {
        val taskId = java.util.UUID.randomUUID().toString()
        val scope = "fds:invoke"
    }

    private class Origin(private val context: RequestContext? = external.get()) {
        val remote = app.fds.RemoteCaller.active
        private val who = app.fds.RemoteCaller.who
        private val agent = if (remote) app.fds.Workspaces.REMOTE else app.fds.Workspaces.currentId()

        fun <T> bind(block: () -> T): T = app.fds.RemoteCaller.carry(remote, who) {
            val previous = external.get()
            if (context == null) external.remove() else external.set(context)
            try { app.fds.Workspaces.withAgent(agent, block) }
            finally { if (previous == null) external.remove() else external.set(previous) }
        }
    }

    private data class PendingCall(
        val origin: Origin,
        val call: ToolCall,
        val epoch: Long,
        val inputGeneration: Any?,
        val authorization: (() -> Boolean)?,
        val screenAllowed: ((String) -> Boolean)?,
        val decision: CageDecision?
    )
    private val pendingCalls = LinkedHashMap<String, PendingCall>()
    private val scopedRandom = java.security.SecureRandom()
    private fun scopedId(id: String) = id.startsWith("local-proof:")
    private fun authorized(check: (() -> Boolean)?): Boolean =
        try { check?.invoke() ?: true } catch (_: Exception) { false }
    private fun authorizationDenied(id: String) =
        ToolResult.Failure(id, ErrorCodes.TARGET_NOT_ALLOWED, "local authorization unavailable or revoked")
    /** 和「没有权限」分开：可以重新提交，不必停下来找用户。 */
    private fun changed(id: String) = ToolResult.Failure(id, ErrorCodes.TARGET_NOT_ALLOWED, CHANGED)
    private fun holds(expected: CageDecision?, now: CageDecision?) =
        if (expected == null || now == null) expected == now else expected.stillCovers(now)
    private val inFlight = HashSet<String>()
    private val running = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.Future<*>>()
    // 1.9.32：结果缓存淘汰后，还记得哪些 id 做过（只存 id，很小），旧 id 再交上来不会重跑
    private val seen = HashSet<String>()
    private val seenOrder = ArrayDeque<String>()
    // 1.9.32：每按一次停止就加一；任务登记时记下当时的值，放进 running 后再对一次，对不上就立刻取消（堵住“提交了还没登记”的空档）
    // 插件各停各的：每个插件一个数，其余的（智能体的任务、外部智能体）共用一个。线程上带着是谁在调用，见 [Origin]
    private val epochs = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private fun lane() = app.fds.plugin.Plugins.caller.orEmpty()
    private val cancelEpoch: Long get() = epochs[lane()] ?: 0L
    /** 会在别的线程上再看的，要先记住是谁。 */
    private fun sameEpoch(epoch: Long): () -> Boolean { val k = lane(); return { (epochs[k] ?: 0L) == epoch } }
    private val runningLane = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** 用户按停止：正在跑的工具全部中断，等待中的审批全部作废。插件有自己的停止，不在内。 */
    fun cancelAll() = cancelLane("")

    private fun cancelLane(key: String) {
        synchronized(lock) {
            epochs.merge(key, 1L, Long::plus)
            val gone = pendingCalls.filterValues { p -> (p.authorization as? RoleAdmission)?.role?.roleId?.takeIf(app.fds.plugin.Plugins::isRole).orEmpty() == key }
            for ((id, pending) in gone) results[id] = CachedResult(
                expired(id, "用户按了停止，这个审批已作废"), (pending.authorization as? RoleAdmission)?.role)
            pendingCalls.keys.removeAll(gone.keys)
        }
        for ((id, f) in running) if (runningLane[id].orEmpty() == key) try { f.cancel(true) } catch (e: Throwable) { }
    }

    private fun expired(id: String, why: String): ToolResult =
        ToolResult.Failure(id, ErrorCodes.INVALID_REQUEST, why)

    fun submit(call: ToolCall): ToolResult {
        if (external.get() != null || call.requestId.startsWith("relay-v3:") || scopedId(call.requestId)) return authorizationDenied(call.requestId)
        return submitInternal(call, null, null)
    }

    /** Same submit path; the existing admission callback carries the pinned local role.
     * This is a restriction on existing capabilities, not a resource proof or grant. */
    private class RoleAdmission(val role: app.fds.Principals.LocalPin, private val call: ToolCall) : () -> Boolean {
        fun identityLive(): Boolean = !app.fds.RemoteCaller.active &&
            app.fds.Workspaces.currentId() == app.fds.Workspaces.agentOfCharacter(role.roleId) &&
            role.live() && !role.chatOnly

        private fun requestedPackage(): String = (call.arguments["package"] as? kotlinx.serialization.json.JsonPrimitive)
            ?.takeIf { it.isString }?.content.orEmpty().trim()

        fun deniesPackageTarget(): Boolean =
            call.toolId in setOf("device.open_app", "device.open_link", "device.apk_resources", "device.apk_asset", "appdata.read", "appdata.write", "appdata.delete") &&
                app.fds.Principals.explicitlyDeniesApp(role.policy, requestedPackage())

        private fun hasAppExclusions() = app.fds.Principals.hasAppExclusions(role.policy)

        private var tapWindow: app.fds.BridgeForeground.WindowStamp? = null
        private var inputTarget: app.fds.tools.screen.TypeTextTool.InputTarget? = null

        private fun allowsApp(pkg: String): Boolean = pkg.isNotBlank() && identityLive() &&
            !app.fds.Principals.explicitlyDeniesApp(role.policy, pkg)

        fun bindActionTarget(): Boolean {
            if (!hasAppExclusions()) return true
            return when (call.toolId) {
                "screen.tap" -> {
                    val window = app.fds.tools.screen.TapTool.captureScopedWindow(call.arguments) ?: return false
                    if (!allowsApp(window.pkg)) return false
                    tapWindow = window
                    true
                }
                "screen.type_text" -> {
                    inputTarget = app.fds.tools.screen.TypeTextTool.captureScopedTarget(call.arguments, ::allowsApp)
                    inputTarget != null
                }
                else -> true
            }
        }

        // Until an adapter can enforce provenance, do not allow it to bypass the restricted read path.
        fun deniesUnverifiedAppRoute(): Boolean = hasAppExclusions() &&
            ((call.toolId == "screen.tap" && tapWindow == null) ||
                (call.toolId == "screen.type_text" && inputTarget == null) ||
                (call.toolId in setOf("device.open_link", "device.apk_resources", "device.apk_asset", "appdata.read", "appdata.write", "appdata.delete") && requestedPackage().isBlank()) ||
                (call.toolId == "device.open_app" && (requestedPackage().isBlank() || call.arguments.keys != setOf("package"))) ||
                app.fds.Principals.opaqueAppRoute(call.toolId))

        /** Reuse reviewed package checks, not a second role authorization store. */
        fun appScope(): ((String) -> Boolean)? {
            if (!hasAppExclusions() || call.toolId !in app.fds.Principals.appScopedTools) return null
            return { pkg -> allowsApp(pkg) && when (call.toolId) {
                "screen.tap" -> tapWindow?.let { window ->
                    val service = app.fds.tools.screen.FdsAccessibilityService.instance
                    service != null && window.pkg == pkg && app.fds.BridgeForeground.current(service, window)
                } == true
                "screen.type_text" -> inputTarget?.let { target ->
                    val service = app.fds.tools.screen.FdsAccessibilityService.instance
                    service != null && target.window.pkg == pkg && target.current(service)
                } == true
                "device.open_app", "device.open_link", "device.apk_resources", "device.apk_asset", "appdata.read", "appdata.write", "appdata.delete" -> pkg == requestedPackage()
                else -> true
            } }
        }

        fun inputScope(): ((android.view.accessibility.AccessibilityNodeInfo) -> Boolean)? {
            val target = inputTarget ?: return null
            return { node ->
                val service = app.fds.tools.screen.FdsAccessibilityService.instance
                service != null && allowsApp(target.window.pkg) && target.matches(service, node)
            }
        }

        // Re-evaluated at admission, approval, actual worker start and result publication.
        override fun invoke(): Boolean = identityLive() && !deniesPackageTarget() && !deniesUnverifiedAppRoute()

        // The shared Principals route table is also consulted by non-Coordinator entry points.
    }

    internal fun submit(call: ToolCall, role: app.fds.Principals.LocalPin): ToolResult {
        if (app.fds.RemoteCaller.active || external.get() != null ||
            call.requestId.startsWith("relay-v3:") || scopedId(call.requestId)) return authorizationDenied(call.requestId)
        return app.fds.side.SideScreen.within(app.fds.Principals.localId(role.roleId)) { app.fds.tools.files.FsScope.on(app.fds.Principals.localId(role.roleId)) { submitRole(call, role) } }
    }
    private fun submitRole(call: ToolCall, role: app.fds.Principals.LocalPin): ToolResult {
        val admission = RoleAdmission(role, call)
        if (!authorized { admission.identityLive() }) return authorizationDenied(call.requestId)
        if (admission.deniesPackageTarget()) {
            // No pending approval, launch, or provider fallback is created for explicit exclusions.
            runCatching { audit.record(AuditEvent(clock(), call.requestId, call.toolId, "denied:role_app")) }
            return ToolResult.Failure(call.requestId, ErrorCodes.TARGET_NOT_ALLOWED,
                "该对话角色明确禁止访问此应用（包含分身），不能通过单次审批放开。")
        }
        if (!admission.bindActionTarget() || admission.deniesUnverifiedAppRoute()) {
            runCatching { audit.record(AuditEvent(clock(), call.requestId, call.toolId, "denied:role_unverified_source")) }
            return ToolResult.Failure(call.requestId, ErrorCodes.TARGET_NOT_ALLOWED,
                "该角色设有应用拒绝项；此工具尚不能验证应用来源或操作目标，暂不执行，也不能用单次批准绕过。")
        }
        return submitInternal(call, admission, null)
    }

    // A lifetime check only. Legacy Relay is neither a local proof nor a v3 identity.
    private class RelayAdmission(val live: () -> Boolean, val folders: Set<String>?, val subject: Subject?) : () -> Boolean {
        override fun invoke() = live()
    }

    internal fun submitLegacyRelay(call: ToolCall, screenAllowed: ((String) -> Boolean)? = null,
                                   folders: Set<String>? = null, subject: Subject? = null, live: () -> Boolean): ToolResult {
        if (cage != null && (subject == null || !app.fds.Principals.remote(subject.id)))
            return authorizationDenied(call.requestId)
        if (!app.fds.RemoteCaller.active || external.get() != null ||
            call.requestId.startsWith("relay-v3:") || scopedId(call.requestId))
            return authorizationDenied(call.requestId)
        return submitInternal(call, RelayAdmission(live, folders?.toSet(), subject), screenAllowed)
    }

    /** Local proof adapter only; never expose this ID or callback to an Agent or Relay. */
    internal fun submitScoped(toolId: String, arguments: kotlinx.serialization.json.JsonObject,
                              screenAllowed: ((String) -> Boolean)? = null,
                              authorization: () -> Boolean): ToolResult {
        if (external.get() != null) return authorizationDenied("nested")
        val id = "local-proof:" + ByteArray(32).also { scopedRandom.nextBytes(it) }
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        return submitInternal(ToolCall(id, toolId, arguments), authorization, screenAllowed)
    }

    internal fun cancellationCheck(): () -> Boolean {
        val stop = stopEpoch
        val local = sameEpoch(cancelEpoch); val plugin = lane().isNotEmpty()
        return { (plugin || stopEpoch == stop) && local() }
    }

    // Separate from the local proof route. Never accept a peer-supplied coordinator id.
    internal fun submitExternal(context: RequestContext, arguments: kotlinx.serialization.json.JsonObject,
                                live: () -> Boolean): ToolResult {
        val id = "relay-v3:" + context.taskId
        if (external.get() != null || context.toolId != "calc.eval" ||
            context.connectionId.isBlank() || context.clientId.isBlank() || context.generation <= 0 ||
            context.requestId.isBlank() || context.resource.isBlank() || !authorized(live))
            return authorizationDenied(id)
        val expr = arguments["expr"] as? kotlinx.serialization.json.JsonPrimitive
        if (arguments.size != 1 || expr == null || !expr.isString || expr.content.length !in 1..200)
            return authorizationDenied(id)
        val snapshot = kotlinx.serialization.json.JsonObject(mapOf("expr" to expr))
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(snapshot.toString().toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        if (hash != context.argumentHash) return authorizationDenied(id)
        val descriptor = registry.get(context.toolId)?.descriptor ?: return authorizationDenied(id)
        if (!descriptor.readOnly || descriptor.risk != app.fds.core.tool.RiskLevel.LOW ||
            descriptor.requiredCapabilities != setOf(Capability.LAUNCH_APPS)) return authorizationDenied(id)
        return app.fds.RemoteCaller.run {
            val origin = Origin(context)
            origin.bind {
                submitBound(origin, ToolCall(id, context.toolId, snapshot), RelayAdmission(live, null,
                    Subject(app.fds.Principals.externalId(context.connectionId), context)), null)
            }
        }
    }

    private fun controlsScreen(tool: Tool): Boolean {
        val d = tool.descriptor
        return d.id.startsWith("screen.") || d.id.startsWith("shizuku.") ||
            d.requiredCapabilities.any { it == Capability.ACCESSIBILITY_INPUT ||
                it == Capability.ACCESSIBILITY_TOUCH || it == Capability.ACCESSIBILITY_SERVICE ||
                it == Capability.SCREEN_IMAGE || it == Capability.SHIZUKU }
    }

    private fun inputDenied(call: ToolCall): ToolResult =
        finish(call, ToolResult.Failure(call.requestId, ErrorCodes.TARGET_NOT_ALLOWED,
            "本人确认期间已暂停自动操作，之前的屏幕请求已失效"))

    private fun submitInternal(call: ToolCall, authorization: (() -> Boolean)?, screenAllowed: ((String) -> Boolean)?): ToolResult {
        val origin = Origin()
        return origin.bind { app.fds.side.SideScreen.within(subjectOf(authorization)?.id) { app.fds.tools.files.FsScope.on(subjectOf(authorization)?.id) { submitBound(origin, call, authorization, screenAllowed) } } }
    }

    private fun submitBound(origin: Origin, call: ToolCall, authorization: (() -> Boolean)?,
                            screenAllowed: ((String) -> Boolean)?): ToolResult {
        if (!authorized(authorization)) return authorizationDenied(call.requestId)
        // The experimental compute route is local-only, regardless of descriptor or caller input.
        if (call.toolId == "compute.python" && (authorization !is RoleAdmission || origin.remote))
            return authorizationDenied(call.requestId)
        val generation = confirmationGate.snapshot()
        // 1.9.125：进门就记下停止代数；之后任何时候用户按了停止，这个请求都不会再开始执行
        val epoch = cancelEpoch
        if (!isValidId(call.requestId) || !isValidId(call.toolId)) {
            return ToolResult.Failure(call.requestId, ErrorCodes.INVALID_REQUEST, "invalid request or tool id")
        }
        // 1.9.28：入口就把 requestId 原子地「占住」，两个线程同时交同一个 id（参数不同）时，只有一个能往下走；
        // 之后每条出口都经过 finish() 释放。
        val cached = synchronized(lock) {
            val role = (authorization as? RoleAdmission)?.role
            results[call.requestId]?.let {
                if (external.get() != null || authorization is RelayAdmission || it.role !== role) return authorizationDenied(call.requestId)
                return@synchronized it.result
            }
            // Pending approvals can outlive the bounded result cache; do not overwrite them.
            if (call.requestId in pendingCalls) return authorizationDenied(call.requestId)
            if (call.requestId in seen) return ToolResult.Failure(call.requestId, ErrorCodes.INVALID_REQUEST, "request already handled")
            if (!inFlight.add(call.requestId)) return ToolResult.Failure(call.requestId, ErrorCodes.INVALID_REQUEST, "request already in progress")
            if (role != null) inFlightRoles[call.requestId] = role
            null
        }
        // Do not call the role/authorization provider under the coordinator monitor.
        if (cached != null) return if (authorized(authorization)) cached else authorizationDenied(call.requestId)

        val tool = registry.get(call.toolId)
            ?: return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.UNKNOWN_TOOL, "unknown tool"))

        val inputGeneration = if (controlsScreen(tool)) {
            if (generation == null || !confirmationGate.current(generation)) return inputDenied(call)
            generation
        } else null

        if (call.arguments.toString().length > maxArgumentChars) {
            return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.INVALID_ARGUMENTS, "arguments too large"))
        }
        val errors = SchemaValidator.validate(tool.descriptor.inputSchema, call.arguments)
        if (errors.isNotEmpty()) {
            return finish(
                call,
                ToolResult.Failure(call.requestId, ErrorCodes.INVALID_ARGUMENTS, errors.joinToString("; "))
            )
        }
        tool.problem(call.arguments)?.let { return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.INVALID_ARGUMENTS, it)) }

        hardDeny(authorization, call, tool)?.let { return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.TARGET_NOT_ALLOWED, it)) }
        val cageDecision = verdict(authorization, call, tool)
        val presented = (authorization as? RelayAdmission)?.subject?.expected
        if (presented != null && (cageDecision == null || !presented.stillCovers(cageDecision))) return finish(call, changed(call.requestId))
        if (cageDecision?.verdict == Verdict.DENY) {
            runCatching { audit.record(AuditEvent(clock(), call.requestId, call.toolId, "denied:cage")) }
            return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.TARGET_NOT_ALLOWED, cageDecision.reason))
        }
        // 能力缺失照旧拒绝；要不要问用户，以 Cage 的结论为准，未迁移的主体沿用原规则
        val decision = when (val p = policy.evaluate(tool.descriptor)) {
            is PolicyDecision.Deny -> p
            else -> when (cageDecision?.verdict) {
                Verdict.DIRECT -> PolicyDecision.Allow
                Verdict.ASK -> PolicyDecision.RequireApproval("cage")
                else -> p
            }
        }
        return when (decision) {
            is PolicyDecision.Deny ->
                finish(call, ToolResult.Failure(call.requestId, decision.code, decision.message))
            is PolicyDecision.RequireApproval -> {
                if (external.get() != null) return finish(call, authorizationDenied(call.requestId))
                synchronized(lock) { pendingCalls[call.requestId] = PendingCall(origin, call, epoch, inputGeneration, authorization, screenAllowed, cageDecision) }
                finish(call, ToolResult.PendingApproval(call.requestId, tool.describeAction(call.arguments) + cageDecision?.note.orEmpty().let { if (it.isEmpty()) "" else "\n" + it },
                    if (cageDecision?.verdict == Verdict.ASK) cageDecision.grants else emptySet(), cageDecision?.verdict == Verdict.ASK))
            }
            PolicyDecision.Allow -> run(origin, call, tool, epoch, inputGeneration, authorization, screenAllowed, approved = false, expected = cageDecision)
        }
    }

    private fun hardDeny(a: (() -> Boolean)?, call: ToolCall, tool: Tool): String? =
        try {
            val c = cage; val s = subjectOf(a)
            if (c == null || s == null) hard?.invoke(call.toolId, call.arguments, tool) else c.within(s) { hard?.invoke(call.toolId, call.arguments, tool) }
        } catch (e: Throwable) { "硬禁令检查出错，为了安全先不执行" }

    /** Called by the approval UI after the user taps Allow. */
    fun approve(requestId: String): ToolResult {
        if (external.get() != null || requestId.startsWith("relay-v3:") || scopedId(requestId)) return authorizationDenied(requestId)
        return approveInternal(requestId)
    }

    /** 用户在本机弹窗选了「本次任务」：记下 Core 当时给出的范围，再执行这一步。 */
    internal fun approveForTask(requestId: String): ToolResult {
        if (external.get() != null || requestId.startsWith("relay-v3:") || scopedId(requestId)) return authorizationDenied(requestId)
        return approveInternal(requestId, forTask = true)
    }

    /** Called only by trusted local approval UI, not a remote request. */
    internal fun approveScoped(requestId: String): ToolResult {
        if (external.get() != null || !scopedId(requestId)) return authorizationDenied(requestId)
        return approveInternal(requestId)
    }

    private fun approveInternal(requestId: String, forTask: Boolean = false): ToolResult {
        val pending = takePending(requestId)
            ?: return if (scopedId(requestId)) authorizationDenied(requestId) else existingOrUnknown(requestId)
        if (app.fds.RemoteCaller.active && !pending.origin.remote)
            return finish(pending.call, authorizationDenied(requestId))
        return pending.origin.bind { app.fds.side.SideScreen.within(subjectOf(pending.authorization)?.id) { app.fds.tools.files.FsScope.on(subjectOf(pending.authorization)?.id) { approveBound(pending, forTask) } } }
    }

    private fun approveBound(pending: PendingCall, forTask: Boolean): ToolResult {
        val call = pending.call
        val requestId = call.requestId
        if (!authorized(pending.authorization)) return finish(call, authorizationDenied(requestId))
        val tool = registry.get(call.toolId)
            ?: return finish(call, ToolResult.Failure(requestId, ErrorCodes.UNKNOWN_TOOL, "unknown tool"))
        // 1.9.125：批准之后重新验证——参数、策略（工具可能已不可用）、硬禁令（前台应用可能已经变了）。批准不能放宽硬禁令
        val errors = SchemaValidator.validate(tool.descriptor.inputSchema, call.arguments)
        if (errors.isNotEmpty()) return finish(call, ToolResult.Failure(requestId, ErrorCodes.INVALID_ARGUMENTS, errors.joinToString("; ")))
        val again = policy.evaluate(tool.descriptor)
        if (again is PolicyDecision.Deny) return finish(call, ToolResult.Failure(requestId, again.code, again.message))
        val expected = pending.decision
        if (expected != null) {
            val why = app.fds.CageRuntime.settle(expected, 2_000) { verdict(pending.authorization, call, tool) ?: CageDecision(Verdict.DENY, "权限判断不可用") }
            if (why != null) return finish(call, ToolResult.Failure(requestId, ErrorCodes.TARGET_NOT_ALLOWED, "这一步未执行：$why。请先看屏幕，再重新提交。"))
        }
        val result = run(pending.origin, call, tool, pending.epoch, pending.inputGeneration,
            pending.authorization, pending.screenAllowed, approved = true, expected = expected)
        if (forTask && result is ToolResult.Success && expected?.verdict == Verdict.ASK &&
            expected.grants.isNotEmpty() && authorized(pending.authorization)) {
            // 级别或权限代次变了时 allowTask 自己会拒绝记录；这一步可能已经把手机切到别的应用，不再比较前台
            subjectOf(pending.authorization)?.let { cage?.allowTask(it, expected) }
        }
        return result
    }

    companion object {
        private val external = ThreadLocal<RequestContext>()
        internal fun externalContext(): RequestContext? = external.get()

        // Model file commits must stay on the admitted worker, even after an async prompt.
        private val fileAdmission = ThreadLocal<() -> Boolean>()
        internal fun fileCallLive(): Boolean =
            !Thread.currentThread().isInterrupted && fileAdmission.get()?.invoke() == true

        // Captured by the trusted adapter on the actual admitted worker. A cancellation
        // controller may check the lease from another thread; removal alone is not revocation.
        private class ComputeLease(private val check: () -> Boolean) {
            private val closed = java.util.concurrent.atomic.AtomicBoolean(false)
            fun live(): Boolean = !closed.get() && try { check() } catch (_: Exception) { false }
            fun close() { closed.set(true) }
        }
        private val computeAdmission = ThreadLocal<ComputeLease>()
        internal fun computeCallLease(): (() -> Boolean)? =
            computeAdmission.get()?.takeIf { it.live() }?.let { it::live }

        const val MAX_THREADS = 24
        private const val CHANGED = "前台应用或权限刚变化，这一步未执行。请先看屏幕，再重新提交。"

        /** 每个工具真正开始执行前调用（FDS 用它在 AI 动手机时亮起屏幕边缘的光）。 */
        @Volatile
        var onRun: ((String) -> Unit)? = null

        /** 1.9.66：工具真正执行前调用（FDS 用它在 AI 动文件前先备份，给「撤回」用）。 */
        @Volatile
        var beforeRun: ((String, kotlinx.serialization.json.JsonObject) -> Unit)? = null

        /** 1.9.100：工具执行完调用（成功与否）。FDS 用它在「动屏幕」失败时马上收起提示。 */
        @Volatile
        var afterRun: ((String, Boolean) -> Unit)? = null

        /** 1.9.190：终端透明化——工具开始时给出「怎么用」（工具自己的 describeAction，和审批窗口同一句），结束时给出失败原因。 */
        @Volatile
        var onDetail: ((String, String) -> Unit)? = null
        @Volatile
        var onOutcome: ((String, ToolResult) -> Unit)? = null

        private val all = java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(java.util.WeakHashMap<RequestCoordinator, Boolean>()))

        /** 用户按停止：所有协调器里正在跑的工具都中断。 */
        /** 1.9.142：全局停止代数。按一次停止加一；授权核对它，停止后旧许可全部失效。 */
        @Volatile
        var stopEpoch = 0L
            private set

        /** 只停这一个插件：它正在跑的工具、等着的审批。别人不受影响。 */
        internal fun cancelRole(role: String) { for (c in synchronized(all) { all.toList() }) try { c.cancelLane(role) } catch (e: Throwable) { } }
        private val NO_HANDS = setOf("screen.watch", "screen.touch", "user.help", "playbook")

        fun cancelEverything() {
            synchronized(all) { stopEpoch++ }
            val list = synchronized(all) { all.toList() }
            for (c in list) try { c.cancelAll() } catch (e: Throwable) { }
            app.fds.side.SideScreen.closeAll("用户已停止任务，独立屏幕已关闭") { !app.fds.plugin.Plugins.isRole(it.subject.removePrefix("local:")) }
        }
    }

    init { all.add(this) }

    /** Called by the approval UI after the user taps Deny. */
    fun deny(requestId: String): ToolResult {
        if (external.get() != null || requestId.startsWith("relay-v3:") || scopedId(requestId)) return authorizationDenied(requestId)
        return denyInternal(requestId)
    }

    private fun takePending(requestId: String): PendingCall? = synchronized(lock) {
        // Only a published pending request can be resumed; a racing submit still owns its slot.
        if (requestId in inFlight) return@synchronized null
        pendingCalls.remove(requestId)?.also {
            inFlight.add(requestId)
            (it.authorization as? RoleAdmission)?.role?.let { role -> inFlightRoles[requestId] = role }
        }
    }

    private fun denyInternal(requestId: String): ToolResult {
        val pending = takePending(requestId)
            ?: return if (scopedId(requestId)) authorizationDenied(requestId) else existingOrUnknown(requestId)
        return pending.origin.bind { finish(pending.call, ToolResult.Denied(requestId)) }
    }

    /** 要占用手指的步骤，是谁在做；不占用的返回空。看画面、等人帮忙、自己的隐藏屏幕都不占。 */
    private fun handsOf(tool: Tool, a: (() -> Boolean)?): String? {
        val d = tool.descriptor; if (d.readOnly || app.fds.side.SideScreen.current() != null) return null; val who = subjectOf(a)?.id ?: return null
        val e = app.fds.core.cage.ToolEffects.of(d.id) { "" } ?: return null
        return who.takeIf { d.id.startsWith("device.open") || app.fds.core.cage.Cls.B in e.classes && !e.delegates && d.id !in NO_HANDS }
    }

    private fun run(origin: Origin, call: ToolCall, tool: Tool, epoch: Long, inputGeneration: Any?, authorization: (() -> Boolean)?, screenAllowed: ((String) -> Boolean)?, approved: Boolean, expected: CageDecision?): ToolResult {
        val who = handsOf(tool, authorization) ?: return perform(origin, call, tool, epoch, inputGeneration, authorization, screenAllowed, approved, expected)
        if (!app.fds.tools.screen.HandTurn.wait(who) { cancelEpoch == epoch && authorized(authorization) })
            return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, if (cancelEpoch == epoch) app.fds.tools.screen.HandTurn.BUSY else "用户按了停止"))
        try { return perform(origin, call, tool, epoch, inputGeneration, authorization, screenAllowed, approved, expected) } finally { app.fds.tools.screen.HandTurn.done(who) }
    }

    private fun perform(origin: Origin, call: ToolCall, tool: Tool, epoch: Long, inputGeneration: Any?, authorization: (() -> Boolean)?, screenAllowed: ((String) -> Boolean)?, approved: Boolean, expected: CageDecision?): ToolResult {
        if (!authorized(authorization)) return finish(call, authorizationDenied(call.requestId))
        if (inputGeneration != null && !confirmationGate.current(inputGeneration)) return inputDenied(call)
        // 到这里 requestId 已经被 submit/approve 占住了
        // 1.9.125：执行前一刻：停止了就不开始；硬禁令再查一次；备份失败就不改
        if (cancelEpoch != epoch) return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "用户按了停止"))
        if (app.fds.update.UpgradeGate.closed) return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "正在安装更新，暂时不执行任何操作"))
        hardDeny(authorization, call, tool)?.let { return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.TARGET_NOT_ALLOWED, it)) }
        // 从提交到执行之间，权限、时限、前台应用都可能变了：批准不能放宽拒绝，直接执行的不能变成该问的
        val currentDecision = verdict(authorization, call, tool)
        if (!holds(expected, currentDecision)) return finish(call, changed(call.requestId))
        currentDecision?.let { v ->
            if (v.verdict == Verdict.DENY) return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.TARGET_NOT_ALLOWED, v.reason))
            if (v.verdict == Verdict.ASK && !approved) return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.TARGET_NOT_ALLOWED,
                "权限或前台应用刚变化，这一步未执行，请重新提交。"))
        }
        try { onRun?.invoke(call.toolId) } catch (e: Throwable) { }
        try { onDetail?.invoke(call.toolId, tool.describeAction(call.arguments)) } catch (e: Throwable) { }
        val veto = try { app.fds.Doer.run(subjectOf(authorization)?.id) { guard?.invoke(call.toolId, call.arguments) } } catch (e: Throwable) { "执行前的准备（备份）发生错误，为了能撤回这次先不执行" }
        if (veto != null) {
            try { afterRun?.invoke(call.toolId, false) } catch (e: Throwable) { }
            return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.TARGET_NOT_ALLOWED, veto))
        }
        try { beforeRun?.invoke(call.toolId, call.arguments) } catch (e: Throwable) { }
        val limitMs = maxOf(tool.descriptor.timeoutMs * 2, 30_000L)
        if (cancelEpoch != epoch) return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "用户按了停止"))
        // 升级入场计数：先登记再执行，直到工具线程真正退出才释放（取消 Future 不算退出）。
        // claim 保证只有一方释放：工作线程拿到就由它在 finally 里释放；从没开始就由这里释放。
        if (!app.fds.update.UpgradeGate.tryEnter()) return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "正在安装更新，暂时不执行任何操作"))
        val claim = java.util.concurrent.atomic.AtomicBoolean(false)
        val side = app.fds.side.SideScreen.current()
        // 1.9.193：是哪个智能体发的调用，带到执行线程上（决定用哪个工作区）
        val future = try { pool.submit<kotlinx.serialization.json.JsonObject> { origin.bind { app.fds.side.SideScreen.on(side) { app.fds.tools.files.FsScope.on(subjectOf(authorization)?.id) {
            if (!claim.compareAndSet(false, true)) throw ToolException(ErrorCodes.EXECUTION_FAILED, "已取消")
            try {
                // Recheck on the actual worker after any queueing/preparation.
                if (cancelEpoch != epoch || !authorized(authorization))
                    throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "local authorization unavailable or revoked")
                // Atomic with reserve(). Only the real worker can release this ticket.
                // Gesture callbacks retain their own, independent ticket after dispatch.
                val ticket = inputGeneration?.let {
                    confirmationGate.beginCurrent(it) ?: throw ToolException(
                        ErrorCodes.TARGET_NOT_ALLOWED, "本人确认已使这次屏幕操作失效")
                }
                try {
                    if (call.toolId == "fs.write" || call.toolId == "fs.edit") {
                        fileAdmission.set { cancelEpoch == epoch && !app.fds.update.UpgradeGate.closed && authorized(authorization) }
                    }
                    if (call.toolId == "compute.python" && authorization is RoleAdmission) {
                        val owner = Thread.currentThread()
                        val same = sameEpoch(epoch)
                        computeAdmission.set(ComputeLease {
                            !owner.isInterrupted && same() && !app.fds.update.UpgradeGate.closed &&
                                origin.bind { authorized(authorization) }
                        })
                    }
                    val owner = subjectOf(authorization)
                    val gate = cage
                    fun caged(block: () -> kotlinx.serialization.json.JsonObject): kotlinx.serialization.json.JsonObject {
                        if (gate == null || owner == null) return block()
                        val last = verdict(authorization, call, tool)
                        if (expected == null || last == null || !authorized(authorization) || cancelEpoch != epoch || !expected.stillCovers(last))
                            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, CHANGED)
                        // 直接执行的按最新判断限定；用户同意过的只限当时看到的应用
                        return app.fds.Doer.run(owner.id) { gate.run(owner, tool, if (expected.verdict == Verdict.DIRECT) last.apps else expected.apps, block) }
                    }
                    val roleReadScope = (authorization as? RoleAdmission)?.appScope()?.let { check ->
                        val same = sameEpoch(epoch); { pkg: String -> same() && check(pkg) }
                    }
                    val roleInputScope = (authorization as? RoleAdmission)?.inputScope()?.let { check ->
                        val same = sameEpoch(epoch); { node: android.view.accessibility.AccessibilityNodeInfo -> same() && check(node) }
                    }
                    if (authorization == null || (authorization is RoleAdmission && roleReadScope == null) ||
                        (authorization is RelayAdmission && authorization.folders == null && screenAllowed == null)) {
                        val data = caged { tool.execute(call.arguments) }
                        if (cancelEpoch != epoch || !authorized(authorization))
                            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "角色权限已变化，可能已执行；请核验结果，不要自动重试")
                        data
                    } else ScopedResourceContext.withScope(roleReadScope ?: screenAllowed,
                        (authorization as? RelayAdmission)?.folders, roleInputScope) {
                        val data = caged { tool.execute(call.arguments) }
                        if (cancelEpoch != epoch || !authorized(authorization))
                            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "local authorization unavailable or revoked")
                        data
                    }
                } finally {
                    fileAdmission.remove()
                    computeAdmission.get()?.close()
                    computeAdmission.remove()
                    if (ticket != null) confirmationGate.endInput(ticket)
                }
            } finally { app.fds.update.UpgradeGate.exit() }
        } } } } } catch (e: java.util.concurrent.RejectedExecutionException) {
            if (claim.compareAndSet(false, true)) app.fds.update.UpgradeGate.exit()
            return finish(call, ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "同时运行的工具过多，请稍后重试"))
        }
        runningLane[call.requestId] = lane(); running[call.requestId] = future
        if (cancelEpoch != epoch) future.cancel(true)
        val result: ToolResult = try {
            ToolResult.Success(call.requestId, future.get(limitMs, java.util.concurrent.TimeUnit.MILLISECONDS))
        } catch (e: java.util.concurrent.TimeoutException) {
            future.cancel(true)
            ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "tool timed out")
        } catch (e: java.util.concurrent.ExecutionException) {
            val cause = e.cause
            if (cause is ToolException) ToolResult.Failure(call.requestId, cause.code, cause.message)
            // The exception text is not forwarded: it might contain argument contents.
            else ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "tool execution failed")
        } catch (e: InterruptedException) {
            future.cancel(true)
            ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "tool execution interrupted")
        } catch (e: java.util.concurrent.CancellationException) {
            ToolResult.Failure(call.requestId, ErrorCodes.EXECUTION_FAILED, "用户按了停止")
        } finally {
            running.remove(call.requestId); runningLane.remove(call.requestId)
            if (claim.compareAndSet(false, true)) app.fds.update.UpgradeGate.exit()   // 从未开始执行的由这里释放
        }
        if (call.toolId == "compute.python") {
            // The worker has exited, but the caller may have stopped or lost its role
            // while the result was in transit. Observers receive status only, never stdout.
            fun deliverable(value: ToolResult): ToolResult =
                if (!authorized(authorization) || cancelEpoch != epoch || Thread.currentThread().isInterrupted)
                    authorizationDenied(call.requestId) else value
            val completed = finish(call, deliverable(result), epoch)
            val observed = deliverable(completed)
            try { afterRun?.invoke(call.toolId, observed is ToolResult.Success) } catch (e: Throwable) { }
            val status = deliverable(observed).let {
                when (it) {
                    is ToolResult.Success -> ToolResult.Success(call.requestId, kotlinx.serialization.json.JsonObject(emptyMap()))
                    is ToolResult.Failure -> ToolResult.Failure(call.requestId, it.code, "compute did not complete")
                    else -> it
                }
            }
            try { onOutcome?.invoke(call.toolId, status) } catch (e: Throwable) { }
            return deliverable(observed)
        }
        // A revocation after worker completion must also stop observers and final delivery.
        fun stillLive() = cancelEpoch == epoch && authorized(authorization)
        if (!stillLive()) return finish(call, authorizationDenied(call.requestId))
        try { afterRun?.invoke(call.toolId, result is ToolResult.Success) } catch (e: Throwable) { }
        if (!stillLive()) return finish(call, authorizationDenied(call.requestId))
        try { onOutcome?.invoke(call.toolId, result) } catch (e: Throwable) { }
        return finish(call, if (stillLive()) result else authorizationDenied(call.requestId), epoch)
    }

    // 1.9.125：线程数有上限（以前不限）。等审批的请求不占线程（审批在执行之前），所以不会被审批堵死
    private val pool = java.util.concurrent.ThreadPoolExecutor(
        2, MAX_THREADS, 60L, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.SynchronousQueue()
    ) { r -> Thread(r, "fds-tool").also { it.isDaemon = true } }

    private fun finish(call: ToolCall, result: ToolResult, computeEpoch: Long? = null): ToolResult {
        val delivered = synchronized(lock) {
            val terminal = if (computeEpoch != null && cancelEpoch != computeEpoch)
                authorizationDenied(call.requestId) else result
            // A completed compute request is not a storage or replay API. Preserve the
            // normal deduplication marker and the exact role, but never retain its output.
            val cached = if (call.toolId == "compute.python" && terminal !is ToolResult.PendingApproval)
                expired(call.requestId, "compute request already handled; output is not replayable") else terminal
            results[call.requestId] = CachedResult(cached, inFlightRoles.remove(call.requestId))
            inFlight.remove(call.requestId)
            if (result !is ToolResult.PendingApproval && seen.add(call.requestId)) {
                seenOrder.addLast(call.requestId)
                while (seenOrder.size > 20000) seen.remove(seenOrder.removeFirst())
            }
            // 等审批的不无限堆积：超过 50 个就把最早的作废，并且结果里也标成已过期（不再假装还能批）
            while (pendingCalls.size > 50) {
                val old = pendingCalls.keys.first()
                val pending = pendingCalls.remove(old)
                results[old] = CachedResult(expired(old, "等待审批的请求过多，这个已过期"),
                    (pending?.authorization as? RoleAdmission)?.role)
            }
            terminal
        }
        audit.record(AuditEvent(clock(), call.requestId, call.toolId, outcomeOf(delivered)))
        return delivered
    }

    private fun existingOrUnknown(requestId: String): ToolResult =
        synchronized(lock) { results[requestId] }?.let {
            // Approval/denial replay lacks a trusted role pin; it must not retrieve an old payload.
            if (it.role != null) authorizationDenied(requestId) else it.result
        } ?: ToolResult.Failure(requestId, ErrorCodes.INVALID_REQUEST, "no such request")

    private fun outcomeOf(result: ToolResult): String = when (result) {
        is ToolResult.Success -> "success"
        is ToolResult.Failure -> "failure:" + result.code
        is ToolResult.PendingApproval -> "pending_approval"
        is ToolResult.Denied -> "denied"
    }

    private fun isValidId(id: String): Boolean = id.isNotBlank() && id.length <= 128
}
