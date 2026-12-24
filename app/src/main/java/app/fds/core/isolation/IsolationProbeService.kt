package app.fds.core.isolation

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import java.io.File

/**
 * Dormant isolation probe. No tool dispatch, network, arbitrary paths, code execution
 * or privileged callbacks. Only reports process identity and fixed canary access.
 * Do not interpret the report as authorization for any device operation.
 */
class IsolationProbeService : Service() {
    private val endpoint = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != PROBE && code != EXERCISE_BROKER && code != ENROLL && code != SNAPSHOT_DIGEST)
                return super.onTransact(code, data, reply, flags)
            // The kernel may add transport flags to a synchronous transaction.
            if (reply == null || (flags and IBinder.FLAG_ONEWAY) != 0) return false
            data.enforceInterface(DESCRIPTOR)
            if (data.hasFileDescriptors()) throw SecurityException("file descriptors are not accepted")
            if (Binder.getCallingUid() != applicationInfo.uid)
                throw SecurityException("invalid probe caller")
            if (code == SNAPSHOT_DIGEST) {
                if (packageName != "app.fds.android.securitytest")
                    throw SecurityException("snapshot probe disabled")
                val callback = data.readStrongBinder() ?: throw SecurityException("missing snapshot callback")
                if (data.dataAvail() != 0) throw SecurityException("invalid snapshot probe payload")
                val request = Parcel.obtain()
                val response = Parcel.obtain()
                var bytes: ByteArray? = null
                val digest = try {
                    request.writeInterfaceToken(SnapshotReadEndpoint.DESCRIPTOR)
                    if (!callback.transact(SnapshotReadEndpoint.READ, request, response, 0) ||
                        response.hasFileDescriptors() || response.dataSize() > 16640) null
                    else {
                        response.readException()
                        if (response.readInt() != 1) null
                        else {
                            // Inspect the encoded byte-array size before allocating.
                            val position = response.dataPosition()
                            val size = response.readInt()
                            response.setDataPosition(position)
                            if (size !in 1..16384 || response.dataAvail() != 4 + ((size + 3) and -4)) null
                            else {
                                val payload = response.createByteArray()
                                bytes = payload
                                if (payload == null || payload.size != size || response.dataAvail() != 0) null
                                else java.security.MessageDigest.getInstance("SHA-256").digest(payload)
                            }
                        }
                    }
                } finally { bytes?.fill(0); request.recycle(); response.recycle() }
                reply.writeNoException()
                reply.writeInt(if (digest == null) 0 else 1)
                if (digest != null) reply.writeByteArray(digest)
                return true
            }
            if (code == ENROLL) {
                val callback = data.readStrongBinder() ?: throw SecurityException("missing enrollment callback")
                if (data.dataAvail() != 16) throw SecurityException("invalid enrollment payload")
                val first = data.readLong()
                val second = data.readLong()
                val request = Parcel.obtain()
                val response = Parcel.obtain()
                val accepted = try {
                    request.writeInterfaceToken(ProbeEnrollmentChallenge.DESCRIPTOR)
                    request.writeLong(first)
                    request.writeLong(second)
                    if (!callback.transact(ProbeEnrollmentChallenge.CHECK, request, response, 0)) false
                    else {
                        response.readException()
                        response.readInt() == 1 && response.dataAvail() == 0
                    }
                } finally { request.recycle(); response.recycle() }
                reply.writeNoException()
                reply.writeInt(if (accepted) 1 else 0)
                return true
            }
            if (code == EXERCISE_BROKER) {
                val callback = data.readStrongBinder() ?: throw SecurityException("missing callback")
                if (data.dataAvail() != 8) throw SecurityException("invalid probe payload")
                val sequence = data.readLong()
                val request = Parcel.obtain()
                val response = Parcel.obtain()
                val accepted = try {
                    request.writeInterfaceToken(ProbeBrokerEndpoint.DESCRIPTOR)
                    request.writeLong(sequence)
                    if (!callback.transact(ProbeBrokerEndpoint.CHECK, request, response, 0)) false
                    else {
                        response.readException()
                        response.readInt() == 1 && response.dataAvail() == 0
                    }
                } finally { request.recycle(); response.recycle() }
                reply.writeNoException()
                reply.writeInt(if (accepted) 1 else 0)
                return true
            }
            if (data.dataAvail() != 0) throw SecurityException("invalid probe payload")
            val uid = Process.myUid()
            // Check the process's own permissions, never the incoming Binder caller's.
            val internet = checkPermission(android.Manifest.permission.INTERNET, Process.myPid(), uid) ==
                PackageManager.PERMISSION_GRANTED
            val canRead = try {
                File(applicationInfo.dataDir, "files/fds-isolation-probe-canary").inputStream().use { it.read() >= 0 }
            } catch (_: Exception) { false }
            reply.writeNoException()
            reply.writeInt(uid)
            reply.writeInt(if (internet) 1 else 0)
            reply.writeInt(if (canRead) 1 else 0)
            return true
        }
    }

    override fun onBind(intent: Intent?): IBinder = endpoint

    companion object {
        internal const val DESCRIPTOR = "app.fds.core.isolation.PROBE_V1"
        internal const val PROBE = IBinder.FIRST_CALL_TRANSACTION
        internal const val EXERCISE_BROKER = IBinder.FIRST_CALL_TRANSACTION + 1
        internal const val ENROLL = IBinder.FIRST_CALL_TRANSACTION + 2
        internal const val SNAPSHOT_DIGEST = IBinder.FIRST_CALL_TRANSACTION + 3
    }
}
