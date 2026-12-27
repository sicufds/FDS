package app.fds.core.kernel.grant

import java.security.SecureRandom
import java.util.Collections

sealed class Subject {
    data class LocalAgent(val runtimeId: String) : Subject()
    data class RemoteClient(val keyFingerprint: String) : Subject()
}

/** Exact action/object keys. Wildcards are valid only in a lease. */
class Scope(keys: Set<String>) {
    val keys: Set<String> = Collections.unmodifiableSet(LinkedHashSet(keys))
    fun allows(key: String): Boolean =
        validKey(key) && (key in keys || "${key.substringBefore(':')}:*" in keys)
    fun containsAll(other: Scope) = other.keys.all { allows(it) }
    internal fun valid(lease: Boolean): Boolean = keys.size in 1..512 &&
        keys.all { validKey(it) && (lease || !it.endsWith(":*")) }
    companion object {
        fun of(vararg k: String) = Scope(k.toSet())
        private val ACTION = Regex("[a-z][a-z0-9._-]{0,63}")
        internal fun validKey(key: String): Boolean {
            if (key.length !in 3..1024 || key.any { it.isISOControl() }) return false
            val i = key.indexOf(':')
            if (i <= 0 || !ACTION.matches(key.substring(0,i))) return false
            val target = key.substring(i+1)
            return target.isNotBlank() && (target == "*" || '*' !in target)
        }
    }
}

class Lease internal constructor(
    val id: String, val subject: Subject, val taskId: String, val epoch: Long,
    val policyVersion: Int, val scope: Scope, val expiresAt: Long, val idleMs: Long,
    @Volatile internal var lastActive: Long
)
class CommitGrant internal constructor(
    val id: String, val leaseId: String, val subject: Subject, val taskId: String,
    val epoch: Long, val policyVersion: Int, val manifestHash: String,
    val scope: Scope, val expiresAt: Long
)
class CommitPermit internal constructor(
    val grantId: String, val leaseId: String, val manifestHash: String,
    val epoch: Long, val scope: Scope
)
/** Immutable process-local consent. Identity prevents reuse even after off -> on. */
internal class PreviewConsent(val enabled: Boolean)

/** Identity-bound handle, not a string or externally supplied task ID. */
class TaskHandle internal constructor(val taskId: String, val subject: Subject, val epoch: Long,
                                      internal val leaseId: String, internal val preview: PreviewConsent? = null)
enum class Outcome { DONE, FAILED, UNKNOWN }

class GrantStore(
    private val now: () -> Long,
    private val epochNow: () -> Long,
    val policyVersion: Int = 1,
    private val random: SecureRandom = SecureRandom()
) {
    companion object {
        const val LEASE_MAX_MS = 600_000L
        const val LEASE_IDLE_MS = 120_000L
        const val COMMIT_MS = 60_000L
        private const val MAX_RECORDS = 256
        private val HASH = Regex("[a-f0-9]{64}")
    }
    private enum class Phase { READY, RUNNING }
    private data class PermitRecord(val original: CommitPermit, val grant: CommitGrant,
                                    var phase: Phase = Phase.READY)
    private val leases = HashMap<String, Lease>()
    private val commits = HashMap<String, CommitGrant>()
    private val permits = HashMap<String, PermitRecord>()
    private var active: TaskHandle? = null
    private var consent = PreviewConsent(false)
    @Synchronized internal fun previewConsent(): PreviewConsent = consent

    @Synchronized internal fun allowPreview(expected: PreviewConsent): Boolean {
        if (expected !== consent || expected.enabled) return false
        consent = PreviewConsent(true)
        return true
    }

    // Invalidate before any cancellation callbacks, even when already disabled.
    @Synchronized internal fun revokePreview() { consent = PreviewConsent(false) }
    private var lastTime: Long? = null
    private var clockFailed = false
    private var lastEpoch: Long? = null
    private var epochFailed = false

    /**
     * Trusted process-wide stop generation. Called under the store monitor.
     * On observing a new generation all previous execution rights die, even
     * when the caller supplied an old handle. Supplier failure/rollback is
     * terminal for this store. Never infer the generation from a request.
     */
    private fun observedEpoch(): Long? {
        if (epochFailed) return null
        val current = try { epochNow() } catch (_: Exception) { null }
        val previous = lastEpoch
        if (current == null || current < 0 ||
            (previous != null && current < previous)) {
            epochFailed = true
            revokeAllLocked()
            return null
        }
        if (previous != null && current != previous) revokeAllLocked()
        lastEpoch = current
        return current
    }

    private fun id(): String? {
        repeat(4) {
            val b = ByteArray(32)
            random.nextBytes(b)
            val s = b.joinToString("") { "%02x".format(it) }
            if (s !in leases && s !in commits && s !in permits) return s
        }
        return null
    }
    private fun t(): Long? {
        if (clockFailed) return null
        val n = try { now() } catch (_: Exception) { null }
        val prev = lastTime
        if (n == null || n < 0 || n > Long.MAX_VALUE - LEASE_MAX_MS ||
            (prev != null && n < prev)) {
            clockFailed = true
            revokeAllLocked()
            return null
        }
        lastTime = n
        val expired = leases.values.filter { !leaseLive(it,n) }.map { it.id }.toSet()
        expired.forEach { revokeLease(it) }
        commits.entries.removeAll { n >= it.value.expiresAt }
        permits.entries.removeAll { it.value.phase == Phase.READY && n >= it.value.grant.expiresAt }
        return n
    }
    private fun leaseLive(l: Lease, n: Long): Boolean =
        leases[l.id] === l && l.policyVersion == policyVersion &&
            n < l.expiresAt && n >= l.lastActive && n - l.lastActive < l.idleMs

    private fun subjectValid(s: Subject) = when (s) {
        is Subject.LocalAgent -> s.runtimeId.length in 1..128 && s.runtimeId.none { it.isISOControl() }
        is Subject.RemoteClient -> HASH.matches(s.keyFingerprint)
    }
    private fun createLease(subject: Subject, taskId: String, epoch: Long, scope: Scope,
                            n: Long, maxMs: Long, idleMs: Long): Lease? {
        if (!subjectValid(subject) || epoch < 0 || !scope.valid(true) ||
            taskId.length !in 1..128 || taskId.any { it.isISOControl() } ||
            maxMs <= 0 || idleMs <= 0 || leases.size >= MAX_RECORDS) return null
        val key = id() ?: return null
        return Lease(key, subject, taskId, epoch, policyVersion, scope,
            n + maxMs.coerceAtMost(LEASE_MAX_MS), idleMs.coerceAtMost(LEASE_IDLE_MS), n)
            .also { leases[it.id] = it }
    }

    /** Section 9: trusted runtime only. Atomically replace the previous task. */
    @Synchronized
    fun beginTask(subject: Subject, epoch: Long, scope: Scope): TaskHandle? =
        if ("script.preview:python-worker" in scope.keys) null
        else beginPinnedTask(subject, epoch, scope, consent)

    @Synchronized
    internal fun beginPinnedTask(subject: Subject, epoch: Long, scope: Scope, expected: PreviewConsent): TaskHandle? {
        val preview = "script.preview:python-worker" in scope.keys
        if (preview && (expected !== consent || !expected.enabled)) return null
        val n = t() ?: return null
        // A late start carrying the old epoch must not revoke a newer task.
        if (observedEpoch() != epoch) return null
        revokeAllLocked()
        val taskId = id() ?: return null
        val l = createLease(subject, taskId, epoch, scope, n, LEASE_MAX_MS, LEASE_IDLE_MS)
            ?: return null
        if (observedEpoch() != epoch) return null
        return TaskHandle(taskId, subject, epoch, l.id, expected.takeIf { preview }).also { active = it }
    }

    @Synchronized
    fun endTask(h: TaskHandle) {
        if (active !== h) return
        revokeLease(h.leaseId)
        active = null
    }

    /**
     * Read-only preview authority uses the existing task lease, never a new
     * grant or a commit permit. These checks do not extend the idle deadline.
     * The host adapter must resolve and verify the actual resource and the
     * user's file policy before opening it; re-check before delivering bytes.
     */
    private fun previewLease(h: TaskHandle, n: Long): Lease? {
        if (!consent.enabled || h.preview !== consent) return null
        if (observedEpoch() != h.epoch || active !== h) return null
        val l = leases[h.leaseId] ?: return null
        if (!leaseLive(l,n) || l.subject != h.subject ||
            l.taskId != h.taskId || l.epoch != h.epoch ||
            "script.preview:python-worker" !in l.scope.keys) return null
        return l
    }

    @Synchronized
    internal fun previewLive(h: TaskHandle): Boolean {
        val n = t() ?: return false
        return previewLease(h,n) != null
    }

    // Final preview authorization and bounded local Parcel copy share the
    // revocation monitor. Never run IPC, file access or user code in copy.
    internal inline fun copyPreviewReply(h: TaskHandle, copy: () -> Unit): Boolean =
        synchronized(this) {
            if (!previewLive(h)) false else {
                copy()
                true
            }
        }

    /** Exact file-read resource AND permission to deliver to this preview worker.
     *  No write, wildcard request, bare root key, or implicit recipient upgrade. */
    @Synchronized
    internal fun previewReadAllowed(h: TaskHandle, resourceKey: String): Boolean {
        val n = t() ?: return false
        val l = previewLease(h,n) ?: return false
        return resourceKey.startsWith("file.read:") &&
            Scope.validKey(resourceKey) && !resourceKey.endsWith(":*") &&
            l.scope.allows(resourceKey) &&
            l.scope.allows("file.preview.python:" + resourceKey.substringAfter(':'))
    }

    /** Trusted approval callback must carry the handle captured BEFORE review. */
    @Synchronized
    fun authorizeCommit(h: TaskHandle, epoch: Long, manifestHash: String,
                        keys: Set<String>): CommitPermit? {
        val n = t() ?: return null
        if (observedEpoch() != epoch || active !== h || epoch != h.epoch) return null
        val l = leases[h.leaseId] ?: return null
        if (!leaseLive(l,n) || l.subject != h.subject || l.taskId != h.taskId) return null
        val g = makeCommit(l,manifestHash,Scope(keys),n) ?: return null
        if (observedEpoch() != epoch) return null
        return makePermit(g,l,n)
    }

    private fun makeCommit(l: Lease, hash: String, scope: Scope, n: Long): CommitGrant? {
        if (!leaseLive(l,n) || !HASH.matches(hash) || !scope.valid(false) ||
            !l.scope.containsAll(scope) || commits.size + permits.size >= MAX_RECORDS) return null
        val key = id() ?: return null
        return CommitGrant(key,l.id,l.subject,l.taskId,l.epoch,policyVersion,hash,scope,
            minOf(n + COMMIT_MS,l.expiresAt))
    }
    private fun makePermit(g: CommitGrant, l: Lease, n: Long): CommitPermit {
        val p = CommitPermit(g.id,l.id,g.manifestHash,g.epoch,g.scope)
        permits[g.id] = PermitRecord(p,g)
        l.lastActive = n
        return p
    }
    private fun liveRecord(p: CommitPermit, n: Long): PermitRecord? {
        if (observedEpoch() != p.epoch) return null
        val record = permits[p.grantId] ?: return null
        if (record.original !== p) return null
        val g = record.grant
        val l = leases[g.leaseId] ?: return null
        if (!leaseLive(l,n) || g.epoch != l.epoch || g.policyVersion != policyVersion ||
            g.subject != l.subject || g.taskId != l.taskId || !l.scope.containsAll(g.scope)) return null
        return record
    }

    /** Consume the execution right once, BEFORE writing WAL begin. */
    @Synchronized
    fun start(p: CommitPermit): Boolean {
        val n = t() ?: return false
        val r = liveRecord(p,n) ?: return false
        if (r.phase != Phase.READY || n >= r.grant.expiresAt) return false
        r.phase = Phase.RUNNING
        return true
    }

    /** Re-check the trusted epoch on every resource check. Already-started
     *  side effects still require the executor's cancellation/recovery path. */
    @Synchronized
    fun check(p: CommitPermit, resourceKey: String): Boolean {
        val n = t() ?: return false
        val r = liveRecord(p,n) ?: return false
        if (r.phase != Phase.RUNNING || !Scope.validKey(resourceKey) ||
            resourceKey.endsWith(":*") || !r.grant.scope.allows(resourceKey)) return false
        leases[r.grant.leaseId]?.lastActive = n
        return true
    }

    /** No state transition reopens a closed permit, regardless of outcome. */
    @Synchronized
    fun close(p: CommitPermit, outcome: Outcome) {
        if (permits[p.grantId]?.original === p) permits.remove(p.grantId)
        // Outcome belongs in the durable execution WAL, not in this authority store.
    }

    private fun revokeLease(id: String) {
        leases.remove(id)
        commits.entries.removeAll { it.value.leaseId == id }
        permits.entries.removeAll { it.value.grant.leaseId == id }
        if (active?.leaseId == id) active = null
    }
    private fun revokeAllLocked() {
        leases.clear(); commits.clear(); permits.clear(); active = null
    }
    @Synchronized fun revokeAll() = revokeAllLocked()
}

/** One store. Trusted runtime pins one TaskHandle per task; stop epoch comes from RequestCoordinator. */
object Grants {
    private val clockOrigin = System.nanoTime()
    val store = GrantStore(
        now = { (System.nanoTime() - clockOrigin) / 1_000_000 },
        epochNow = { app.fds.core.execution.RequestCoordinator.stopEpoch }
    )
    val local = Subject.LocalAgent("fds-app")
    /** Current task handle (for pinning BEFORE an approval is shown). */
    @Volatile private var task: TaskHandle? = null
    /** 插件不占这个位置，智能体的任务同时在跑时，它的步骤也不能算到那个任务头上。 */
    val current: TaskHandle? get() = if (app.fds.plugin.Plugins.caller != null) null else task
    fun epoch(): Long = app.fds.core.execution.RequestCoordinator.stopEpoch
    // Resolve package identity and directories outside both locks. Never sample
    // a newer stop epoch or consent to authorize an older scope.
    internal fun beginTask(roleId: String? = null, resolve: (Boolean) -> Scope): TaskHandle? {
        val expected = store.previewConsent()
        val stop = epoch()
        val scope = resolve(expected.enabled)
        val subject = roleId?.let { Subject.LocalAgent("role:$it") } ?: local
        return synchronized(this) {
            store.beginPinnedTask(subject, stop, scope, expected)?.also { task = it }
        }
    }

    /** Policy edits revoke only the matching role's active lease. */
    @Synchronized internal fun revokeRole(roleId: String) {
        val h = task ?: return
        if (h.subject == Subject.LocalAgent("role:$roleId")) endTask(h)
    }
    /** Ends exactly this task; an old task can never revoke a newer one. */
    @Synchronized
    fun endTask(h: TaskHandle?) {
        if (h == null) return
        store.endTask(h)
        if (task === h) task = null
    }
}
