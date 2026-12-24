package app.fds.core.isolation

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock

/**
 * Synthetic IPC broker for verifying the boundary. Never dispatches a tool.
 * The trusted owner must supply a verified worker UID and the specific remote
 * Binder from a locally established service connection. No public registration.
 */
internal class ProbeBrokerEndpoint(workerUid: Int, private val worker: IBinder) :
    Binder(), AutoCloseable {
    private val gate = BrokerSessionGate(workerUid, Process.myUid(),
        { SystemClock.elapsedRealtime() }, 60_000, 8)
    private val death = IBinder.DeathRecipient { gate.close() }

    init {
        require(worker !is Binder) { "a remote worker is required" }
        try {
            worker.linkToDeath(death, 0)
        } catch (e: Exception) {
            gate.close()
            throw e
        }
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != CHECK) return super.onTransact(code, data, reply, flags)
        // The kernel may add transport flags to a synchronous transaction.
        if (reply == null || (flags and IBinder.FLAG_ONEWAY) != 0) return false
        data.enforceInterface(DESCRIPTOR)
        if (data.hasFileDescriptors()) throw SecurityException("file descriptors are not accepted")
        if (data.dataAvail() != 8) throw SecurityException("invalid probe payload")
        val sequence = data.readLong()
        // Caller UID is taken from the kernel transaction, never the parcel.
        val accepted = gate.consume(Binder.getCallingUid(), sequence)
        reply.writeNoException()
        reply.writeInt(if (accepted) 1 else 0)
        return true
    }

    override fun close() {
        gate.close()
        try { worker.unlinkToDeath(death, 0) } catch (_: Exception) { }
    }

    companion object {
        const val DESCRIPTOR = "app.fds.core.isolation.BROKER_PROBE_V1"
        const val CHECK = IBinder.FIRST_CALL_TRANSACTION
    }
}
