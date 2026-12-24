package app.fds.core.isolation

import android.content.Context
import android.os.Process
import app.fds.BuildConfig

/** Native experiment; callable only in the security-test isolated service after admission. */
internal object EmbeddedPythonRuntime {
    data class Result(val ok: Boolean, val output: String, val truncated: Boolean)
    private external fun executeNative(source: ByteArray): ByteArray?

    fun evaluate(context: Context, source: String): Result? {
        if (!BuildConfig.FDS_EMBEDDED_PYTHON || context.packageName !in app.fds.core.isolation.ComputeHosts.ALLOWED ||
            Process.myUid() == context.applicationInfo.uid) return null
        val bytes = source.toByteArray(Charsets.UTF_8)
        if (bytes.size !in 1..16384 || bytes.any { it == 0.toByte() }) return null
        return try {
            // Fixed signed-APK library. Never a path chosen by a model or a runtime download.
            System.loadLibrary("fds_embed_python")
            val reply = executeNative(bytes) ?: return null
            if (reply.size !in 2..4002 || reply[0].toInt() !in 0..1 || reply[1].toInt() !in 0..1)
                return null
            val ok = reply[0].toInt() == 1
            val truncated = reply[1].toInt() == 1
            if (!ok && (reply.size != 2 || truncated)) return null
            Result(ok, String(reply, 2, reply.size - 2, Charsets.UTF_8), truncated)
        } catch (_: LinkageError) { null } catch (_: Exception) { null }
    }
}
