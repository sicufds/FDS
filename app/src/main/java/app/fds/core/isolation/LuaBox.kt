package app.fds.core.isolation

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import app.fds.tools.code.LuaSandbox
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/** Lua 解释器住的隔离进程：系统给的临时身份，没有 FDS 的文件、权限和网络。跑完一次就结束，不留给下一次。 */
class LuaBoxService : Service() {
    private val endpoint = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != LuaBox.RUN || reply == null) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(LuaBox.NAME)
            val host = applicationInfo.uid
            if (Binder.getCallingUid() != host || Process.myUid() == host) throw SecurityException("不是隔离进程")
            val limit = data.readLong().coerceIn(1L, LuaBox.MAX_MS); val source = data.readString().orEmpty()
            // 解释器自己停不下来时，整个进程一起结束
            Thread({ try { Thread.sleep(limit + 1500) } catch (_: InterruptedException) { }; Process.killProcess(Process.myPid()) }, "fds-lua-guard").apply { isDaemon = true }.start()
            val r = LuaSandbox.run(source, limit)
            reply.writeNoException(); reply.writeInt(Process.myUid())
            reply.writeString(r.output); reply.writeString(r.result?.take(LuaSandbox.MAX_OUT)); reply.writeString(r.error?.take(4000)); reply.writeInt(if (r.timedOut) 1 else 0)
            return true
        }
    }
    override fun onBind(intent: Intent?): IBinder = endpoint
    override fun onUnbind(intent: Intent?): Boolean { Process.killProcess(Process.myPid()); return false }
}

internal object LuaBox {
    const val NAME = "app.fds.core.isolation.LUA_V1"
    const val RUN = IBinder.FIRST_CALL_TRANSACTION
    const val MAX_MS = 30_000L
    /** message 可以直接给用户看。 */
    class Trouble(message: String) : Exception(message)
    private val turn = AtomicLong()
    /** 上一次是用什么身份跑的，测试用来核对真的换了身份。 */
    @Volatile internal var lastUid = 0

    /** 只能在后台线程调用。隔离进程起不来就报错，不会改在 FDS 自己的进程里跑。 */
    fun run(c: Context, code: String, limitMs: Long): LuaSandbox.Result {
        val app = c.applicationContext; val ready = CompletableFuture<IBinder?>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, b: IBinder?) { ready.complete(b) }
            override fun onServiceDisconnected(name: ComponentName?) { ready.complete(null) }
            override fun onBindingDied(name: ComponentName?) { ready.complete(null) }
            override fun onNullBinding(name: ComponentName?) { ready.complete(null) }
        }
        try {
            // 每次一个新名字，就是每次一个新进程
            val bound = try { app.bindIsolatedService(Intent(app, LuaBoxService::class.java), Context.BIND_AUTO_CREATE, "r" + turn.incrementAndGet(), { it.run() }, conn) } catch (_: Exception) { false }
            val b = (if (bound) ready.get(8, TimeUnit.SECONDS) else null) ?: throw Trouble("Lua 的隔离进程没有启动，请再试一次")
            if (b is Binder) throw Trouble("Lua 没有在隔离进程里，已拒绝运行")
            val job = FutureTask { call(b, code, limitMs) }
            Thread(job, "fds-lua-call").apply { isDaemon = true }.start()
            return job.get(limitMs + 4000, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) { throw Trouble("Lua 没有按时回应，已停止") }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); throw Trouble("已停止") }
        catch (_: ExecutionException) { throw Trouble("Lua 进程意外结束，可能是内存不够") }
        finally { try { app.unbindService(conn) } catch (_: Exception) { } }
    }

    private fun call(b: IBinder, code: String, limitMs: Long): LuaSandbox.Result {
        val q = Parcel.obtain(); val r = Parcel.obtain()
        try {
            q.writeInterfaceToken(NAME); q.writeLong(limitMs); q.writeString(code)
            check(b.transact(RUN, q, r, 0)); r.readException()
            lastUid = r.readInt(); check(lastUid != Process.myUid())
            return LuaSandbox.Result(r.readString().orEmpty(), r.readString(), r.readString(), r.readInt() == 1)
        } finally { q.recycle(); r.recycle() }
    }
}
