package app.fds.core.isolation

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import app.fds.BuildConfig
import org.luaj.vm2.Globals
import org.luaj.vm2.LuaString
import org.luaj.vm2.LuaValue
import org.luaj.vm2.Varargs
import org.luaj.vm2.compiler.LuaC
import org.luaj.vm2.lib.BaseLib
import org.luaj.vm2.lib.PackageLib
import org.luaj.vm2.lib.StringLib
import org.luaj.vm2.lib.TableLib
import org.luaj.vm2.lib.VarArgFunction
import org.luaj.vm2.lib.jse.JseMathLib
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Single-APK experiment: no helper APK, callback, resource grant or device API.
 * Lua and opt-in embedded Python share the same disposable process lifecycle. */
class IsolatedComputeService : Service() {
    private val used = AtomicBoolean(false)
    private val endpoint = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != RUN && code != CANCEL && code != RUN_PYTHON) return super.onTransact(code, data, reply, flags)
            if (code == RUN_PYTHON && !BuildConfig.FDS_EMBEDDED_PYTHON)
                throw SecurityException("embedded Python disabled")
            data.enforceInterface(DESCRIPTOR)
            val host = applicationInfo.uid
            if (packageName !in app.fds.core.isolation.ComputeHosts.ALLOWED ||
                Binder.getCallingUid() != host || Process.myUid() == host ||
                data.hasFileDescriptors()) throw SecurityException("invalid compute caller")
            if (code == CANCEL) {
                if (flags and IBinder.FLAG_ONEWAY == 0 || data.dataAvail() != 0)
                    throw SecurityException("invalid compute cancel")
                Process.killProcess(Process.myPid())
                return true
            }
            if (reply == null || flags and IBinder.FLAG_ONEWAY != 0 || data.dataSize() > 17000)
                throw SecurityException("invalid compute envelope")
            val source = data.readString() ?: throw SecurityException("missing source")
            if (source.length !in 1..8192 || data.dataAvail() != 0 || !used.compareAndSet(false, true))
                throw SecurityException("invalid or reused compute")
            // Separate Java watchdog, even if the script ignores an interrupt.
            val deadline = SystemClock.elapsedRealtime() + WORKER_MS
            Thread({
                while (SystemClock.elapsedRealtime() < deadline)
                    SystemClock.sleep(50)
                Process.killProcess(Process.myPid())
            }, "fds-single-apk-watchdog").apply { isDaemon = true }.start()
            val identity = Binder.clearCallingIdentity()
            try {
                val uid = Process.myUid()
                val network = checkPermission(android.Manifest.permission.INTERNET, Process.myPid(), uid) ==
                    PackageManager.PERMISSION_GRANTED
                val hostData = try {
                    File(applicationInfo.dataDir, "files/fds-single-compute-canary").inputStream().use { it.read() >= 0 }
                } catch (_: Exception) { false }
                if (network || hostData || uid == host) throw SecurityException("isolation check failed")
                val result = if (code == RUN_PYTHON) {
                    val python = EmbeddedPythonRuntime.evaluate(this@IsolatedComputeService, source)
                        ?: throw IllegalStateException("embedded Python unavailable")
                    Evaluation(python.ok, python.output, python.truncated)
                } else evaluate(source)
                reply.writeNoException()
                reply.writeInt(uid)
                reply.writeInt(if (result.ok) 1 else 0)
                reply.writeString(result.output)
                reply.writeInt(if (result.truncated) 1 else 0)
                return true
            } finally { Binder.restoreCallingIdentity(identity) }
        }
    }

    override fun onBind(intent: Intent?): IBinder = endpoint
    override fun onUnbind(intent: Intent?): Boolean {
        Process.killProcess(Process.myPid())
        return false
    }

    private data class Evaluation(val ok: Boolean, val output: String, val truncated: Boolean)
    private fun evaluate(source: String): Evaluation {
        val out = StringBuilder()
        var truncated = false
        fun append(value: String) {
            val remaining = MAX_OUTPUT - out.length
            if (value.length > remaining) truncated = true
            if (remaining > 0) out.append(value.take(remaining))
        }
        fun emit(value: LuaValue) {
            // Avoid invoking model-provided __tostring or decoding unbounded Lua strings.
            when (value) {
                is LuaString -> {
                    val remaining = MAX_OUTPUT - out.length
                    val length = minOf(value.m_length, remaining)
                    if (length < value.m_length) truncated = true
                    if (length > 0) append(String(value.m_bytes, value.m_offset, length, Charsets.UTF_8))
                }
                else -> when (value.type()) {
                    LuaValue.TNUMBER, LuaValue.TBOOLEAN, LuaValue.TNIL -> append(value.tojstring())
                    else -> append("[value]")
                }
            }
        }
        return try {
            val globals = Globals()
            globals.load(BaseLib())
            // Libraries register in package.loaded; remove package and require afterwards.
            globals.load(PackageLib())
            globals.load(TableLib())
            globals.load(StringLib())
            globals.load(JseMathLib())
            LuaC.install(globals)
            for (name in listOf("dofile", "loadfile", "load", "require", "package", "collectgarbage",
                    "luajava", "debug", "io", "os", "coroutine"))
                globals.set(name, LuaValue.NIL)
            globals.get("string").set("dump", LuaValue.NIL)
            globals.set("print", object : VarArgFunction() {
                override fun invoke(args: Varargs): Varargs {
                    for (i in 1..args.narg()) {
                        if (i > 1) append("\t")
                        emit(args.arg(i))
                    }
                    append("\n")
                    return LuaValue.NONE
                }
            })
            // Text source only. No path, bytecode, or model-provided host functions.
            val result = globals.load(java.io.ByteArrayInputStream(source.toByteArray(Charsets.UTF_8)),
                "compute", "t", globals).call()
            if (!result.isnil()) emit(result)
            Evaluation(true, out.toString(), truncated)
        } catch (_: Exception) {
            Evaluation(false, "", false)
        }
    }

    companion object {
        internal const val DESCRIPTOR = "app.fds.core.isolation.COMPUTE_LUA_BETA_V1"
        internal const val RUN = IBinder.FIRST_CALL_TRANSACTION
        internal const val CANCEL = IBinder.FIRST_CALL_TRANSACTION + 1
        internal const val RUN_PYTHON = IBinder.FIRST_CALL_TRANSACTION + 2
        internal const val MAX_OUTPUT = 4000
        internal const val WORKER_MS = 5000L
    }
}
