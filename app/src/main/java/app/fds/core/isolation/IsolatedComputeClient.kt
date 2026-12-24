package app.fds.core.isolation

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import app.fds.BuildConfig
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Synthetic test entry point, not registered as a model tool. No UID-sharing fallback. */
internal object IsolatedComputeClient {
    data class Result(val uid: Int, val ok: Boolean, val output: String, val truncated: Boolean)
    private val calls = SingleFlightDeadline(15_000)
    private val quarantine = AtomicReference<IBinder?>()

    fun run(context: Context, source: String, revoked: () -> Boolean = { false },
            observe: ((() -> Boolean) -> Unit)? = null): Result? =
        runTyped(context, source, IsolatedComputeService.RUN, revoked, observe)

    fun runPython(context: Context, source: String, revoked: () -> Boolean = { false },
                  observe: ((() -> Boolean) -> Unit)? = null): Result? {
        if (!BuildConfig.FDS_EMBEDDED_PYTHON) return null
        return runTyped(context, source, IsolatedComputeService.RUN_PYTHON, revoked, observe)
    }

    private fun runTyped(context: Context, source: String, transaction: Int, revoked: () -> Boolean,
                         observe: ((() -> Boolean) -> Unit)?): Result? {
        if (context.packageName !in app.fds.core.isolation.ComputeHosts.ALLOWED ||
            source.length !in 1..8192 || Looper.myLooper() == Looper.getMainLooper()) return null
        val stopped = AtomicBoolean(false)
        val start = SystemClock.elapsedRealtime()
        val wanted = { !stopped.get() && !revoked() && SystemClock.elapsedRealtime() - start < 15_000 }
        return try {
            calls.run { runBound(context.applicationContext, source, transaction, wanted, observe) }?.takeIf { wanted() }
        } catch (_: Exception) { null } finally { stopped.set(true) }
    }

    private fun runBound(app: Context, source: String, transaction: Int, wanted: () -> Boolean,
                         observe: ((() -> Boolean) -> Unit)?): Result? {
        val old = quarantine.get()
        if (old != null) {
            if (old.isBinderAlive) return null
            quarantine.compareAndSet(old, null)
        }
        if (!wanted()) return null
        val component = ComponentName(app, IsolatedComputeService::class.java)
        val ready = CountDownLatch(1)
        val exited = CountDownLatch(1)
        val remote = AtomicReference<IBinder?>()
        val done = AtomicBoolean(false)
        val cancelled = AtomicBoolean(false)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (name == component) remote.set(binder)
                ready.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) {
                remote.set(null)
                ready.countDown()
            }
            override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
            override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
        }
        fun cancel(binder: IBinder) {
            if (!cancelled.compareAndSet(false, true)) return
            val data = Parcel.obtain()
            try {
                data.writeInterfaceToken(IsolatedComputeService.DESCRIPTOR)
                binder.transact(IsolatedComputeService.CANCEL, data, null, IBinder.FLAG_ONEWAY)
            } catch (_: Exception) { } finally { data.recycle() }
        }

        var bound = false
        var watched: IBinder? = null
        var death: IBinder.DeathRecipient? = null
        var result: Result? = null
        try {
            // Different instance names ensure isolated instances are never intentionally reused.
            val instance = UUID.randomUUID().toString().replace("-", "")
            bound = app.bindIsolatedService(Intent().setComponent(component), Context.BIND_AUTO_CREATE,
                instance, app.mainExecutor, connection)
            if (!bound || !ready.await(5, TimeUnit.SECONDS) || !wanted()) return null
            val binder = remote.get() ?: return null
            if (binder is Binder || !binder.isBinderAlive) return null
            val recipient = IBinder.DeathRecipient { exited.countDown() }
            binder.linkToDeath(recipient, 0)
            watched = binder
            death = recipient
            Thread({
                while (!done.get() && exited.count != 0L) {
                    if (!(try { wanted() } catch (_: Exception) { false })) {
                        cancel(binder)
                        break
                    }
                    SystemClock.sleep(50)
                }
            }, "fds-single-apk-cancel").apply { isDaemon = true }.start()
            val request = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                request.writeInterfaceToken(IsolatedComputeService.DESCRIPTOR)
                request.writeString(source)
                observe?.invoke { binder.isBinderAlive }
                if (!wanted() || !binder.transact(transaction, request, reply, 0) ||
                    reply.hasFileDescriptors() || reply.dataSize() > 8400) return null
                reply.readException()
                val uid = reply.readInt()
                val ok = reply.readInt()
                val output = reply.readString() ?: return null
                val truncated = reply.readInt()
                if (reply.dataAvail() != 0 || uid <= 0 || uid == Process.myUid() ||
                    ok !in 0..1 || truncated !in 0..1 || output.length > IsolatedComputeService.MAX_OUTPUT ||
                    remote.get() !== binder || !wanted()) return null
                result = Result(uid, ok == 1, output, truncated == 1)
            } finally { request.recycle(); reply.recycle() }
        } finally {
            done.set(true)
            watched?.let { cancel(it) }
            if (bound) try { app.unbindService(connection) } catch (_: Exception) { }
            val binder = watched
            val recipient = death
            if (binder != null && recipient != null) {
                try {
                    if (binder.isBinderAlive && !exited.await(2, TimeUnit.SECONDS)) result = null
                } finally {
                    if (binder.isBinderAlive) {
                        quarantine.set(binder)
                        result = null
                    }
                    try { binder.unlinkToDeath(recipient, 0) } catch (_: Exception) { }
                }
            }
        }
        return result?.takeIf { wanted() }
    }
}
