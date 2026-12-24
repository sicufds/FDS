package app.fds.core.isolation

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import java.security.SecureRandom

/**
 * One-use kernel-UID enrollment for the trusted, explicitly bound probe service.
 * Never accept a worker Binder supplied by a remote client or script.
 * The dedicated callback is delivered only through that bound service.
 * This is an IPC identity check, not a tool grant or proof of arbitrary code isolation.
 */
internal class ProbeEnrollmentChallenge : Binder(), AutoCloseable {
    private val random = SecureRandom()
    private val first = random.nextLong()
    private val second = random.nextLong()
    private val started = SystemClock.elapsedRealtime()
    private var closed = false
    private var uid: Int? = null

    internal fun writeChallenge(parcel: Parcel) {
        parcel.writeLong(first)
        parcel.writeLong(second)
    }

    @Synchronized
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != CHECK) return super.onTransact(code, data, reply, flags)
        if (reply == null || (flags and IBinder.FLAG_ONEWAY) != 0) return false
        data.enforceInterface(DESCRIPTOR)
        if (data.hasFileDescriptors() || data.dataAvail() != 16)
            throw SecurityException("invalid enrollment payload")
        val a = data.readLong()
        val b = data.readLong()
        val caller = Binder.getCallingUid()
        val age = SystemClock.elapsedRealtime() - started
        val accepted = !closed && uid == null && age in 0..10_000 &&
            caller > 0 && caller != Process.myUid() && a == first && b == second
        if (accepted) uid = caller
        else close()
        reply.writeNoException()
        reply.writeInt(if (accepted) 1 else 0)
        return true
    }

    @Synchronized
    fun takeUid(): Int? {
        val age = SystemClock.elapsedRealtime() - started
        val result = if (!closed && age in 0..10_000) uid else null
        close()
        return result
    }

    @Synchronized
    override fun close() {
        closed = true
        uid = null
    }

    companion object {
        const val DESCRIPTOR = "app.fds.core.isolation.ENROLL_PROBE_V1"
        const val CHECK = IBinder.FIRST_CALL_TRANSACTION
    }
}

internal object ProbeWorkerEnrollment {
    /** Synchronous probe, called off the UI thread by the trusted local owner. */
    fun open(worker: IBinder): ProbeBrokerEndpoint? = try {
        enrollUid(worker)?.let { ProbeBrokerEndpoint(it, worker) }
    } catch (_: Exception) { null }

    /** Test-profile owner only; worker must come from the explicit local service binding. */
    fun openSnapshot(context: android.content.Context, worker: IBinder,
                     broker: app.fds.relay.LocalSnapshotBroker,
                     request: app.fds.relay.LocalGrantGate.Request): SnapshotReadEndpoint? {
        if (context.packageName != "app.fds.android.securitytest" ||
            request.tool != app.fds.relay.LocalSnapshotBroker.TOOL ||
            request.argumentBytes.size != 72 || request.signature.size !in 8..80) return null
        // Freeze the exact proof before the potentially blocking enrollment.
        val frozen = request.copy(argumentBytes = request.argumentBytes.copyOf(),
            signature = request.signature.copyOf())
        return try {
            enrollUid(worker)?.let { SnapshotReadEndpoint(it, worker, broker, frozen) }
        } catch (_: Exception) { null }
    }

    private fun enrollUid(worker: IBinder): Int? {
        if (worker is Binder || !worker.isBinderAlive) return null
        val challenge = ProbeEnrollmentChallenge()
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(IsolationProbeService.DESCRIPTOR)
            data.writeStrongBinder(challenge)
            challenge.writeChallenge(data)
            if (!worker.transact(IsolationProbeService.ENROLL, data, reply, 0)) null
            else {
                reply.readException()
                if (reply.readInt() != 1 || reply.dataAvail() != 0) null
                else {
                    val uid = challenge.takeUid()
                    if (uid == null || !worker.isBinderAlive) null else uid
                }
            }
        } catch (_: Exception) { null }
        finally {
            challenge.close()
            data.recycle()
            reply.recycle()
        }
    }
}
