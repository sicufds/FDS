package app.fds.securityworker

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import app.fds.workerprotocol.WorkerIdentity
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.nio.file.Files
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.EnumSet
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** FsProgram preview and a security-test-only computation mode, in a disposable worker process. */
class PythonFilePreviewService : Service() {
    private val used = AtomicBoolean(false)
    // A SIGKILL skips Python/Java finally. Before the next admitted job,
    // delete only prior preview-* workspaces, without following symlinks.
    // Bounded traversal: excessive or inaccessible leftovers fail closed.
    // This is cleanup, not secure erasure or protection from hostile same-UID code.
    private fun eraseWorkspace(path: Path) {
        var entries = 0
        fun charge() { check(++entries <= 4096) { "preview workspace cleanup budget" } }
        Files.walkFileTree(path, EnumSet.noneOf(FileVisitOption::class.java), 32,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    charge()
                    return FileVisitResult.CONTINUE
                }
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    charge()
                    Files.delete(file)
                    return FileVisitResult.CONTINUE
                }
                override fun postVisitDirectory(dir: Path, exc: java.io.IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    return FileVisitResult.CONTINUE
                }
            })
    }

    private fun purgePreviousWorkspaces() {
        var roots = 0
        Files.newDirectoryStream(cacheDir.toPath(), "preview-*").use { dirs ->
            for (dir in dirs) {
                check(++roots <= 16) { "preview workspace count" }
                eraseWorkspace(dir)
            }
        }
    }

    private val endpoint = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != RUN && code != CANCEL && code != COMPUTE) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(DESCRIPTOR)
            val caller = Binder.getCallingUid()
            val identityCheck = Binder.clearCallingIdentity()
            val hostUid = try {
                WorkerIdentity.hostUid(this@PythonFilePreviewService,
                    BuildConfig.FDS_WORKER_PRODUCTION, BuildConfig.FDS_WORKER_CERT_SHA256)
            } finally { Binder.restoreCallingIdentity(identityCheck) }
            if (hostUid == null || caller != hostUid || caller == Process.myUid())
                throw SecurityException("invalid preview caller")
            if (code == CANCEL) {
                if (flags and IBinder.FLAG_ONEWAY == 0 || data.hasFileDescriptors() || data.dataAvail() != 0)
                    throw SecurityException("invalid cancel request")
                // Kill only our own process. No PID from the host or Python.
                Process.killProcess(Process.myPid())
                return true
            }
            if (reply == null || flags and IBinder.FLAG_ONEWAY != 0) return false
            val compute = code == COMPUTE
            // No general Python entry point in a signed production Worker.
            if (compute && BuildConfig.FDS_WORKER_PRODUCTION)
                throw SecurityException("compute experiment disabled")
            if (data.hasFileDescriptors() || data.dataAvail() > 262144)
                throw SecurityException("invalid preview envelope")
            val source = data.readString() ?: throw SecurityException("missing source")
            val init = if (compute) "" else data.readString() ?: throw SecurityException("missing library")
            val library = if (compute) "" else data.readString() ?: throw SecurityException("missing library")
            val callback = data.readStrongBinder() ?: throw SecurityException("missing broker")
            if (source.length !in 1..65536 || init.length > 1024 ||
                (!compute && library.length !in 1..32768) || data.dataAvail() != 0 ||
                !used.compareAndSet(false, true)) throw SecurityException("invalid or reused preview")
            // Independent Java watchdog: Python cannot delay this by staying in
            // its interpreter loop. Same-process malicious native code could
            // still defeat it; this is not an OS-enforced hostile-code deadline.
            val deadline = SystemClock.elapsedRealtime() + EXECUTION_LIMIT_MS
            Thread({
                while (SystemClock.elapsedRealtime() < deadline) {
                    SystemClock.sleep(minOf(250L, maxOf(1L, deadline - SystemClock.elapsedRealtime())))
                }
                Process.killProcess(Process.myPid())
            }, "fds-preview-watchdog").apply { isDaemon = true }.start()
            val hostDeath = IBinder.DeathRecipient { Process.killProcess(Process.myPid()) }
            try { callback.linkToDeath(hostDeath, 0) }
            catch (_: Exception) { Process.killProcess(Process.myPid()); return false }
            val identity = Binder.clearCallingIdentity()
            var ws: File? = null
            // Compute receives no resource broker, even though the inert Binder tracks host death.
            val bridge = if (compute) null else PreviewBridge(callback)
            try {
                val result = try {
                    check(checkPermission(android.Manifest.permission.INTERNET,
                        Process.myPid(), Process.myUid()) == PackageManager.PERMISSION_DENIED)
                    purgePreviousWorkspaces()
                    val work = Files.createTempDirectory(cacheDir.toPath(), "preview-").toFile()
                    ws = work
                    if (!compute) {
                        val pkg = File(work, "phone").also { check(it.mkdir()) }
                        File(pkg, "__init__.py").writeText(init)
                        File(pkg, "files.py").writeText(library)
                    }
                    File(work, "_fds_program.py").writeText(source)
                    if (!Python.isStarted()) Python.start(AndroidPlatform(this@PythonFilePreviewService))
                    val runner = Python.getInstance().getModule("fds_sandbox")
                    val output = if (compute) runner.callAttr("run_compute", work.path, "_fds_program.py")
                        else runner.callAttr("run", work.path, "_fds_program.py", bridge)
                    output.toString().takeIf { it.length <= 32768 } ?: ERROR
                } catch (_: Throwable) { ERROR }
                reply.writeNoException()
                reply.writeString(result)
                return true
            } finally {
                bridge?.close()
                try { callback.unlinkToDeath(hostDeath, 0) } catch (_: Exception) { }
                // Best effort, not a trusted erasure guarantee for untrusted scripts.
                try { ws?.let { eraseWorkspace(it.toPath()) } } catch (_: Exception) { }
                Binder.restoreCallingIdentity(identity)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = endpoint

    override fun onUnbind(intent: Intent?): Boolean {
        // Audit hooks and interpreter state must never be reused by the next preview.
        Process.killProcess(Process.myPid())
        return false
    }

    companion object {
        private const val DESCRIPTOR = WorkerIdentity.DESCRIPTOR
        private const val RUN = IBinder.FIRST_CALL_TRANSACTION
        private const val CANCEL = IBinder.FIRST_CALL_TRANSACTION + 1
        private const val COMPUTE = IBinder.FIRST_CALL_TRANSACTION + 2
        private const val EXECUTION_LIMIT_MS = 20_000L
        private const val ERROR = "{\"ok\":false,\"error\":\"独立文件预演未完成\"}"
    }
}

/** Python receives only this callback. The host independently checks every operation. */
class PreviewBridge(private val broker: IBinder) {
    private val closed = AtomicBoolean(false)
    fun close() { closed.set(true) }
    fun call(tool: String, args: String): String {
        if (closed.get() || tool !in ALLOWED || args.length > 65536) return DENIED
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeString(tool)
            data.writeString(args)
            if (!broker.transact(IBinder.FIRST_CALL_TRANSACTION, data, reply, 0) ||
                reply.hasFileDescriptors() || reply.dataSize() > 262160) return DENIED
            reply.readException()
            val result = reply.readString() ?: return DENIED
            if (closed.get() || reply.dataAvail() != 0 || result.length > 131072) DENIED else result
        } catch (_: Exception) { DENIED }
        finally { data.recycle(); reply.recycle() }
    }

    companion object {
        private const val DESCRIPTOR = "app.fds.FILE_PREVIEW_BROKER_V1"
        private val ALLOWED = setOf("__fs_list", "__fs_stat", "__fs_hash", "__fs_read", "__fs_manifest", "__say")
        private const val DENIED = "{\"ok\":false,\"message\":\"预演能力不可用\"}"
    }
}
