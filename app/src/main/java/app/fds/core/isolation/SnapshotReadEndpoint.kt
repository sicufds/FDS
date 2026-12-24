package app.fds.core.isolation

import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import app.fds.relay.LocalGrantGate
import app.fds.relay.LocalSnapshotBroker

/**
 * One-use, fixed signed read for a locally enrolled isolated worker.
 * Worker cannot supply a path, resource ID, range, tool name or new proof.
 * Only the trusted host chooses the exact request before creating this Binder.
 * A worker may retain bytes delivered to it; revocation cannot recall them.
 */
internal class SnapshotReadEndpoint(
    workerUid: Int, private val worker: IBinder,
    private val broker: LocalSnapshotBroker,
    request: LocalGrantGate.Request
) : Binder(), AutoCloseable {
    private val gate = BrokerSessionGate(workerUid, Process.myUid(),
        { SystemClock.elapsedRealtime() }, 10_000, 1)
    private var proof: LocalGrantGate.Request? = request.copy(
        argumentBytes = request.argumentBytes.copyOf(), signature = request.signature.copyOf())
    private val death = IBinder.DeathRecipient { close() }

    init {
        require(worker !is Binder)
        require(request.tool == LocalSnapshotBroker.TOOL &&
            request.argumentBytes.size == 72 && request.signature.size in 8..80)
        try { worker.linkToDeath(death, 0) }
        catch (e: Exception) { close(); throw e }
    }

    @Synchronized
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code != READ) return super.onTransact(code, data, reply, flags)
        if (reply == null || (flags and IBinder.FLAG_ONEWAY) != 0) return false
        data.enforceInterface(DESCRIPTOR)
        if (data.hasFileDescriptors() || data.dataAvail() != 0)
            throw SecurityException("invalid snapshot request")
        val caller = Binder.getCallingUid()
        val p = proof
        if (p == null || !gate.consume(caller, 1L)) {
            reply.writeNoException()
            reply.writeInt(0)
            return true
        }
        // Consume once even when the proof is invalid or the resource removed.
        proof = null
        var bytes: ByteArray? = null
        try {
            if (worker.isBinderAlive && gate.live(caller)) bytes = broker.read(p)
            val deliver = bytes != null && worker.isBinderAlive && gate.live(caller) &&
                broker.deliveryAllowed(p)
            reply.writeNoException()
            reply.writeInt(if (deliver) 1 else 0)
            if (deliver) reply.writeByteArray(bytes)
            return true
        } finally {
            bytes?.fill(0)
            p.argumentBytes.fill(0)
            p.signature.fill(0)
            close()
        }
    }

    @Synchronized
    override fun close() {
        gate.close()
        proof?.let { it.argumentBytes.fill(0); it.signature.fill(0) }
        proof = null
        try { worker.unlinkToDeath(death, 0) } catch (_: Exception) { }
    }

    companion object {
        const val DESCRIPTOR = "app.fds.core.isolation.SNAPSHOT_READ_V1"
        const val READ = IBinder.FIRST_CALL_TRANSACTION
    }
}
