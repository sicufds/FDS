package app.fds.securityworker

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File

/**
 * Disposable test-only separate application UID. Unlike isolatedProcess,
 * this app owns a private writable runtime directory. No requested permissions.
 * Fixed digest operations only; bounded bytes, no source, paths or callbacks.
 */
class PythonWorkerProbeService : Service() {
    private val endpoint = object : Binder() {
        @Synchronized
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != RUN && code != DIGEST_BYTES) return super.onTransact(code, data, reply, flags)
            if (reply == null || flags and IBinder.FLAG_ONEWAY != 0) return false
            data.enforceInterface(DESCRIPTOR)
            if (data.hasFileDescriptors() || data.dataSize() > 16640)
                throw SecurityException("invalid probe envelope")
            if (code == RUN && data.dataAvail() != 0)
                throw SecurityException("invalid probe payload")
            val caller = Binder.getCallingUid()
            val host = try { packageManager.getApplicationInfo(HOST, 0) }
                catch (_: Exception) { throw SecurityException("host unavailable") }
            if (caller != host.uid || caller == Process.myUid() ||
                packageManager.getPackagesForUid(caller)?.toSet() != setOf(HOST) ||
                packageManager.checkSignatures(caller, Process.myUid()) != PackageManager.SIGNATURE_MATCH)
                throw SecurityException("invalid probe caller")

            if (code == DIGEST_BYTES) {
                val pos = data.dataPosition()
                if (data.dataAvail() < 4) throw SecurityException("missing data")
                val size = data.readInt()
                data.setDataPosition(pos)
                if (size !in 1..16384 || data.dataAvail() != 4 + ((size + 3) and -4))
                    throw SecurityException("invalid data size")
                val bytes = data.createByteArray() ?: throw SecurityException("missing data")
                try {
                    if (bytes.size != size || data.dataAvail() != 0)
                        throw SecurityException("invalid data payload")
                    val identity = Binder.clearCallingIdentity()
                    try {
                        val digest = try {
                            if (checkPermission(android.Manifest.permission.INTERNET,
                                    Process.myPid(), Process.myUid()) == PackageManager.PERMISSION_GRANTED)
                                null
                            else {
                                if (!Python.isStarted())
                                    Python.start(AndroidPlatform(this@PythonWorkerProbeService))
                                val hex = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
                                val hash = Python.getInstance().getModule("fds_worker_probe")
                                    .callAttr("digest_hex", hex).toString()
                                hash.takeIf { it.matches(Regex("[a-f0-9]{64}")) }
                            }
                        } catch (_: Throwable) { null }
                        reply.writeNoException()
                        reply.writeInt(if (digest == null) 0 else 1)
                        if (digest != null) reply.writeString(digest)
                        return true
                    } finally { Binder.restoreCallingIdentity(identity) }
                } finally { bytes.fill(0) }
            }

            val identity = Binder.clearCallingIdentity()
            try {
                val uid = Process.myUid()
                val internet = checkPermission(android.Manifest.permission.INTERNET,
                    Process.myPid(), uid) == PackageManager.PERMISSION_GRANTED
                val hostReadable = try {
                    File(host.dataDir, "files/fds-isolation-probe-canary").inputStream().use { it.read() >= 0 }
                } catch (_: Exception) { false }
                val ownStorage = try {
                    val f = File.createTempFile("runtime-probe-", ".tmp", cacheDir)
                    try {
                        f.writeText("synthetic")
                        f.readText() == "synthetic"
                    } finally { f.delete() }
                } catch (_: Exception) { false }

                var stage = "PLATFORM"
                val result = if (internet || hostReadable || !ownStorage) "BOUNDARY_DENIED"
                else try {
                    if (!Python.isStarted()) {
                        val platform = AndroidPlatform(this@PythonWorkerProbeService)
                        stage = "START"
                        Python.start(platform)
                    }
                    stage = "IMPORT"
                    val module = Python.getInstance().getModule("fds_worker_probe")
                    stage = "EXECUTE"
                    if (module.callAttr("digest").toString() == EXPECTED) "RUNTIME_OK" else "BAD_DIGEST"
                } catch (e: Throwable) {
                    val type = when (e) {
                        is SecurityException -> "SECURITY"
                        is java.io.IOException -> "IO"
                        is LinkageError -> "LINKAGE"
                        is RuntimeException -> "RUNTIME"
                        else -> "OTHER"
                    }
                    "${stage}_FAILED_${type}"
                }
                reply.writeNoException()
                reply.writeInt(uid)
                reply.writeInt(if (internet) 1 else 0)
                reply.writeInt(if (hostReadable) 1 else 0)
                reply.writeInt(if (ownStorage) 1 else 0)
                reply.writeString(result)
                return true
            } finally { Binder.restoreCallingIdentity(identity) }
        }
    }

    override fun onBind(intent: Intent?): IBinder = endpoint

    companion object {
        private const val HOST = "app.fds.android.securitytest"
        private const val DESCRIPTOR = "app.fds.securityworker.PYTHON_PROBE_V1"
        private const val RUN = IBinder.FIRST_CALL_TRANSACTION
        private const val DIGEST_BYTES = IBinder.FIRST_CALL_TRANSACTION + 1
        private const val EXPECTED =
            "039058c6f2c0cb492c533b0a4d14ef77cc0f78abccced5287d84a1a2011cfb81"
    }
}
