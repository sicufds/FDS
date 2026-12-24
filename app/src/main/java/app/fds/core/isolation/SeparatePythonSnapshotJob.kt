package app.fds.core.isolation

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import app.fds.relay.LocalGrantGate
import app.fds.relay.LocalSnapshotBroker
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Test-profile-only, host-initiated fixed computation over one authorized
 * snapshot range. No capability callback, arbitrary source, or tool dispatch.
 * The worker is an independent application with its own persistent storage;
 * it is not an isolatedProcess and may retain delivered bytes.
 */
internal object SeparatePythonSnapshotJob {
    private const val HOST = "app.fds.android.securitytest"
    private const val WORKER = "app.fds.android.pythonworker"
    private const val SERVICE = "app.fds.securityworker.PythonWorkerProbeService"
    private const val DESCRIPTOR = "app.fds.securityworker.PYTHON_PROBE_V1"
    private val calls = SingleFlightDeadline(10_000)

    fun digest(context: Context, broker: LocalSnapshotBroker,
               request: LocalGrantGate.Request): String? {
        if (context.packageName != HOST || Looper.myLooper() == Looper.getMainLooper() ||
            request.tool != LocalSnapshotBroker.PYTHON_DIGEST_TOOL || request.argumentBytes.size != 72 ||
            request.signature.size !in 8..80) return null
        val proof = request.copy(argumentBytes = request.argumentBytes.copyOf(),
            signature = request.signature.copyOf())
        val cancelled = AtomicBoolean(false)
        val began = SystemClock.elapsedRealtime()
        val wanted = {
            val age = SystemClock.elapsedRealtime() - began
            !cancelled.get() && age in 0L until 10_000L
        }
        // Do not clear the frozen proof in the caller: a timed-out worker
        // could still be using it. It is not a private key.
        return try {
            calls.run { runBound(context.applicationContext, broker, proof, wanted) }
                ?.takeIf { wanted() && broker.pythonDigestDeliveryAllowed(proof) }
        } catch (_: Exception) { null }
        finally { cancelled.set(true) }
    }

    private fun workerUid(app: Context): Int? {
        val pm = app.packageManager
        return try {
            val info = pm.getPackageInfo(WORKER, PackageManager.GET_PERMISSIONS)
            val uid = info.applicationInfo?.uid ?: return null
            if (uid == Process.myUid() || info.sharedUserId != null ||
                pm.getPackagesForUid(uid)?.toSet() != setOf(WORKER) ||
                pm.checkSignatures(Process.myUid(), uid) != PackageManager.SIGNATURE_MATCH ||
                info.requestedPermissions.orEmpty().isNotEmpty() ||
                pm.checkPermission(android.Manifest.permission.INTERNET, WORKER) !=
                    PackageManager.PERMISSION_DENIED) null else uid
        } catch (_: Exception) { null }
    }

    private fun runBound(app: Context, broker: LocalSnapshotBroker,
                         proof: LocalGrantGate.Request, wanted: () -> Boolean): String? {
        val uid = workerUid(app) ?: return null
        if (!wanted() || !broker.pythonDigestDeliveryAllowed(proof)) return null
        val component = ComponentName(WORKER, SERVICE)
        val remote = AtomicReference<IBinder?>()
        val ready = CountDownLatch(1)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                if (name == component) remote.set(service)
                ready.countDown()
            }
            override fun onServiceDisconnected(name: ComponentName) {
                remote.set(null)
                ready.countDown()
            }
            override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
            override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
        }
        var bound = false
        var bytes: ByteArray? = null
        try {
            bound = app.bindService(Intent().setComponent(component), connection, Context.BIND_AUTO_CREATE)
            if (!bound || !ready.await(5, TimeUnit.SECONDS) || !wanted()) return null
            val worker = remote.get() ?: return null
            if (worker is Binder || !worker.isBinderAlive || workerUid(app) != uid) return null
            bytes = broker.readForPythonDigest(proof) ?: return null
            val data = Parcel.obtain()
            val reply = Parcel.obtain()
            try {
                data.writeInterfaceToken(DESCRIPTOR)
                data.writeByteArray(bytes)
                if (!wanted() || !worker.isBinderAlive || remote.get() !== worker ||
                    !broker.pythonDigestDeliveryAllowed(proof)) return null
                if (!worker.transact(IBinder.FIRST_CALL_TRANSACTION + 1, data, reply, 0) ||
                    reply.hasFileDescriptors() || reply.dataSize() > 512) return null
                reply.readException()
                if (reply.readInt() != 1) return null
                val result = reply.readString() ?: return null
                return result.takeIf { reply.dataAvail() == 0 &&
                    it.matches(Regex("[a-f0-9]{64}")) && wanted() &&
                    broker.pythonDigestDeliveryAllowed(proof) && remote.get() === worker }
            } finally { data.recycle(); reply.recycle() }
        } finally {
            bytes?.fill(0)
            if (bound) try { app.unbindService(connection) } catch (_: Exception) { }
        }
    }
}
