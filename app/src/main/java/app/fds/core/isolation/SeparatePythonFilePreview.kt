package app.fds.core.isolation

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import app.fds.BuildConfig
import app.fds.TaskFixture
import app.fds.workerprotocol.WorkerIdentity
import app.fds.core.kernel.grant.Grants
import app.fds.core.kernel.grant.TaskHandle
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Replacement for the interpreter step of the existing FsProgram preview.
 * Explicit emulator or privately signed production profile. The callback is FsProgram's read-only
 * adapter and manifest collector; no ToolRegistry, apply, or commit access.
 */
internal object SeparatePythonFilePreview {
    private val production = BuildConfig.FDS_WORKER_PRODUCTION
    private val pin = BuildConfig.FDS_WORKER_CERT_SHA256
    private val HOST = WorkerIdentity.host(production)
    private val WORKER = WorkerIdentity.worker(production)
    private const val SERVICE = WorkerIdentity.SERVICE
    private const val DESCRIPTOR = WorkerIdentity.DESCRIPTOR
    private const val CANCEL = IBinder.FIRST_CALL_TRANSACTION + 1
    private const val COMPUTE = IBinder.FIRST_CALL_TRANSACTION + 2
    private const val ERROR = "独立文件预演未完成；没有执行变更"
    private const val TIMEOUT = 30_000L
    private val calls = SingleFlightDeadline(TIMEOUT)
    // An unsuccessfully terminated process must never receive a fresh job.
    // The exact Binder, not a reusable numeric PID, is retained.
    private val quarantined = AtomicReference<IBinder?>(null)

    private fun previousWorkerGone(): Boolean {
        val old = quarantined.get() ?: return true
        if (old.isBinderAlive) return false
        quarantined.compareAndSet(old, null)
        return quarantined.get() == null
    }

    // Only the trusted FsProgram adapter calls this. The task is captured
    // by the runtime, not chosen by the worker or from a global current task.
    // Adapter must enforce previewReadAllowed on each actual canonical resource.
    fun run(context: Context, task: TaskHandle, source: String, init: String, library: String,
            callback: (String, String) -> String, isCancelled: () -> Boolean): JSONObject {
        if (context.packageName != HOST || Looper.myLooper() == Looper.getMainLooper() ||
            source.length !in 1..65536 || init.length > 1024 || library.length !in 1..32768 ||
            !Grants.store.previewLive(task))
            return failure()
        val cancelled = AtomicBoolean(false)
        val start = SystemClock.elapsedRealtime()
        val wanted = {
            !cancelled.get() && !isCancelled() &&
                SystemClock.elapsedRealtime() - start in 0L until TIMEOUT &&
                Grants.store.previewLive(task)
        }
        return try {
            calls.run { runBound(context.applicationContext, task, source, init, library, callback, wanted) }
                ?.takeIf { wanted() } ?: failure()
        } catch (_: Exception) { failure() }
        finally { cancelled.set(true) }
    }

    /** D1 experiment: synthetic scripts only, inaccessible to production and ToolRegistry.
     * Same process lifecycle/slot as preview, but no resource grant or callable broker.
     * The separate app UID is not a per-task isolated UID.
     */
    fun runComputeTest(context: Context, source: String, isCancelled: () -> Boolean): JSONObject =
        runComputeObserved(context, source, isCancelled, null)

    /** Test host observation only: before synchronous compute IPC, expose a liveness
     * probe for the exact Binder. No Binder handle or Python callback is exported. */
    internal fun runComputeObserved(context: Context, source: String, isCancelled: () -> Boolean,
                                    observeTransaction: ((() -> Boolean) -> Unit)?): JSONObject {
        val failed = { JSONObject().put("ok", false).put("error", "独立计算实验未完成") }
        if (production || context.packageName != WorkerIdentity.HOST_TEST ||
            Looper.myLooper() == Looper.getMainLooper() || source.length !in 1..65536)
            return failed()
        val cancelled = AtomicBoolean(false)
        val start = SystemClock.elapsedRealtime()
        val wanted = {
            !cancelled.get() && !isCancelled() &&
                SystemClock.elapsedRealtime() - start in 0L until TIMEOUT
        }
        return try {
            calls.run { runBound(context.applicationContext, null, source, "", "", null, wanted, observeTransaction) }
                ?.takeIf { wanted() } ?: failed()
        } catch (_: Exception) { failed() }
        finally { cancelled.set(true) }
    }

    private fun failure() = JSONObject().put("ok", false).put("error", ERROR)

    private fun workerUid(app: Context): Int? =
        WorkerIdentity.workerUid(app, production, pin)

    /** No arbitrary PID or tool call: cancel only this exact bound Binder. */
    private fun cancelWorker(worker: IBinder) {
        val data = Parcel.obtain()
        try {
            data.writeInterfaceToken(DESCRIPTOR)
            worker.transact(CANCEL, data, null, IBinder.FLAG_ONEWAY)
        } catch (_: Exception) { }
        finally { data.recycle() }
    }

    private fun runBound(app: Context, task: TaskHandle?, source: String, init: String, library: String,
                          callback: ((String, String) -> String)?, wanted: () -> Boolean,
                          observeTransaction: ((() -> Boolean) -> Unit)? = null): JSONObject? {
        val compute = task == null
        if (compute && (production || callback != null)) return null
        if (!compute && callback == null) return null
        if (!previousWorkerGone()) return null
        val uid = workerUid(app) ?: return null
        if (!wanted()) return null
        val component = ComponentName(WORKER, SERVICE)
        val remote = AtomicReference<IBinder?>()
        val ready = CountDownLatch(1)
        val broker = if (task != null && callback != null) PreviewEndpoint(uid, task, callback, wanted) else null
        // Bare Binder: host-death signal only. No transaction handles tool requests.
        val lifetime = broker ?: Binder()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                if (name == component) remote.set(service)
                ready.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) {
                remote.set(null)
                broker?.close()
                ready.countDown()
            }
            override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
            override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
        }
        var bound = false
        var watched: IBinder? = null
        var deathRecipient: IBinder.DeathRecipient? = null
        val exited = CountDownLatch(1)
        var result: JSONObject? = null
        val controlDone = AtomicBoolean(false)
        val cancelSent = AtomicBoolean(false)
        fun requestCancel(worker: IBinder) {
            if (cancelSent.compareAndSet(false, true)) cancelWorker(worker)
        }
        try {
            bound = app.bindService(Intent().setComponent(component), connection, Context.BIND_AUTO_CREATE)
            if (!bound || !ready.await(5, TimeUnit.SECONDS) || !wanted()) return null
            val worker = remote.get() ?: return null
            if (worker is Binder || !worker.isBinderAlive || workerUid(app) != uid) return null
            val death = IBinder.DeathRecipient { broker?.close(); exited.countDown() }
            worker.linkToDeath(death, 0)
            watched = worker
            deathRecipient = death
            // Do not wait for the synchronous Python transaction to return.
            // Close the broker first, then request worker self-termination.
            Thread({
                while (!controlDone.get()) {
                    val live = try { wanted() } catch (_: Exception) { false }
                    if (!live) {
                        broker?.close()
                        requestCancel(worker)
                        break
                    }
                    if (exited.count == 0L) break
                    SystemClock.sleep(50)
                }
            }, "fds-preview-cancel").apply { isDaemon = true }.start()
            run {
                val data = Parcel.obtain()
                val reply = Parcel.obtain()
                try {
                    data.writeInterfaceToken(DESCRIPTOR)
                    data.writeString(source)
                    if (!compute) {
                        data.writeString(init)
                        data.writeString(library)
                    }
                    data.writeStrongBinder(lifetime)
                    val transaction = if (compute) COMPUTE else IBinder.FIRST_CALL_TRANSACTION
                    if (compute) observeTransaction?.invoke { worker.isBinderAlive }
                    if (!wanted() || !worker.transact(transaction, data, reply, 0) ||
                        reply.hasFileDescriptors() || reply.dataSize() > 65600) return null
                    reply.readException()
                    val json = reply.readString() ?: return null
                    if (reply.dataAvail() != 0 || json.length > 32768 || !wanted() ||
                        remote.get() !== worker) return null
                    val parsed = JSONObject(json)
                    if (!compute && parsed.optBoolean("ok") && broker?.completed() != true) return null
                    result = parsed
                } finally { data.recycle(); reply.recycle() }
            }
        } finally {
            controlDone.set(true)
            broker?.close()
            // The result was copied from Binder before sending cancellation.
            // Unbind is still a second independent cooperative cleanup path.
            watched?.let { requestCancel(it) }
            if (bound) try { app.unbindService(connection) } catch (_: Exception) { }
            val worker = watched
            val death = deathRecipient
            if (worker != null && death != null) {
                try {
                    // Do not accept success until death of the exact bound
                    // process is observed. A stuck call retains SingleFlight's slot.
                    if (worker.isBinderAlive && !exited.await(3, TimeUnit.SECONDS)) result = null
                } finally {
                    if (worker.isBinderAlive) {
                        quarantined.set(worker)
                        result = null
                    }
                    try { worker.unlinkToDeath(death, 0) } catch (_: Exception) { }
                }
            }
        }
        return result
    }

    /** One task, one caller UID, bounded serial callbacks and exactly one manifest. */
    private class PreviewEndpoint(
        private val uid: Int,
        private val task: TaskHandle,
        private val callback: (String, String) -> String,
        private val wanted: () -> Boolean
    ) : Binder(), AutoCloseable {
        private val closed = AtomicBoolean(false)
        private val slot = Semaphore(1)
        private val manifested = AtomicBoolean(false)
        private var count = 0
        private var total = 0

        private fun live() = !closed.get() && wanted()
        fun completed() = live() && manifested.get()

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != IBinder.FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            if (reply == null || flags and IBinder.FLAG_ONEWAY != 0) return false
            data.enforceInterface("app.fds.FILE_PREVIEW_BROKER_V1")
            if (Binder.getCallingUid() != uid || data.hasFileDescriptors() ||
                data.dataAvail() > 131200) throw SecurityException("invalid preview caller/envelope")
            val tool = data.readString() ?: throw SecurityException("missing operation")
            val args = data.readString() ?: throw SecurityException("missing arguments")
            if (data.dataAvail() != 0 || tool !in ALLOWED || args.length > 65536)
                throw SecurityException("invalid preview operation")
            if (!live() || !slot.tryAcquire()) throw SecurityException("preview unavailable")
            try {
                if (!live() || manifested.get() || ++count > 128 ||
                    total + args.length > 1048576) {
                    close()
                    throw SecurityException("preview exhausted")
                }
                total += args.length
                val identity = Binder.clearCallingIdentity()
                val result = try { callback(tool, args) }
                    finally { Binder.restoreCallingIdentity(identity) }
                if (!live() || result.length > 131072 || total + result.length > 1048576) {
                    close()
                    throw SecurityException("preview response exhausted")
                }
                total += result.length
                if (tool == "__fs_manifest") {
                    if (!JSONObject(result).optBoolean("ok")) {
                        close()
                        throw SecurityException("invalid manifest")
                    }
                    manifested.set(true)
                }
                // Only a nonempty successful read can reach the emulator barrier.
                // No paths, payloads, grants or Binder objects enter the fixture.
                val observe = TaskFixture.observeReads && tool == "__fs_read" &&
                    JSONObject(result).let { it.optBoolean("ok") &&
                        !it.optJSONObject("data")?.optString("b64").isNullOrEmpty() }
                if (observe) TaskFixture.pauseRead()
                // Revocation and copying to the local reply are ordered. Binder
                // transport may complete later, after onTransact returns.
                val copied = Grants.store.copyPreviewReply(task) {
                    if (closed.get()) throw SecurityException("closed preview")
                    reply.writeNoException()
                    reply.writeString(result)
                }
                if (observe) TaskFixture.readOutcome(copied)
                if (!copied) {
                    close()
                    throw SecurityException("revoked preview")
                }
                return true
            } finally { slot.release() }
        }

        override fun close() { closed.set(true) }
    }

    private val ALLOWED = setOf("__fs_list", "__fs_stat", "__fs_hash", "__fs_read", "__fs_manifest", "__say")
}
