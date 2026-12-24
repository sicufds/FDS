package app.fds.core.isolation

import android.content.Context
import androidx.javascriptengine.EvaluationResultSizeLimitExceededException
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.JavaScriptIsolate
import androidx.javascriptengine.JavaScriptSandbox
import androidx.javascriptengine.MemoryLimitExceededException
import androidx.javascriptengine.SandboxDeadException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 安卓官方的 JavaScript 隔离环境（androidx.javascriptengine）：代码在系统 WebView 提供的隔离进程里跑，
 * 没有 FDS 的文件和权限，不能联网，也没有网页接口。
 * 系统只允许一个应用同时有一条连接，所以插件和 AI 跑的代码共用这一条，各用各的环境，互相看不到。
 */
internal object JsBox {
    /** message 可以直接给用户看。 */
    open class Trouble(message: String) : Exception(message)
    /** 旧版 WebView 一次传不了这么多。 */
    class TooBig : Trouble("代码或数据太大，这台手机的「Android System WebView」一次传不了。更新它，或者分成几次处理。")

    private const val HEAP = 128L * 1024 * 1024
    private const val OLD_LIMIT = 400_000
    internal class Link(val box: JavaScriptSandbox) { var users = 0 }
    private val lock = Any()
    private var link: Link? = null

    /** 系统的 WebView 带不带隔离环境。太旧的没有。 */
    val supported: Boolean get() = JavaScriptSandbox.isSupported()

    class Lease internal constructor(private val link: Link, val isolate: JavaScriptIsolate) : AutoCloseable {
        val box get() = link.box
        private var closed = false
        /** 死循环也会停。太旧的版本关掉环境停不下正在跑的代码，只能连进程一起结束。 */
        override fun close() = end(!box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_TERMINATION))
        /** 隔离进程已经没了，下次重新连。 */
        internal fun dead() = end(true)
        private fun end(kill: Boolean) {
            synchronized(this) { if (closed) return; closed = true }
            try { isolate.close() } catch (_: Exception) { }
            release(link, kill)
        }
    }

    /** 只能在后台线程调用。 */
    fun open(c: Context, heap: Long = HEAP): Lease {
        if (!supported) throw Trouble("手机的「Android System WebView」版本太旧，没有隔离环境。请在应用商店更新它，再试一次。")
        val l = synchronized(lock) {
            (link ?: Link(try { JavaScriptSandbox.createConnectedInstanceAsync(c.applicationContext).get(20, TimeUnit.SECONDS) }
                catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw Trouble("已停止") }
                catch (_: Exception) { throw Trouble("隔离环境没有启动，请再试一次。还不行就更新「Android System WebView」。") }).also { link = it }).also { it.users++ }
        }
        return try {
            val p = IsolateStartupParameters()
            if (l.box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE)) p.maxHeapSizeBytes = heap
            Lease(l, l.box.createIsolate(p))
        } catch (e: Exception) { release(l, true); throw Trouble("隔离环境没有启动，请再试一次。") }
    }

    private fun release(l: Link, kill: Boolean) = synchronized(lock) {
        l.users--
        if (l.users <= 0 || kill) { if (link === l) link = null; try { l.box.close() } catch (_: Exception) { } }
    }

    /** 跑一段代码，拿回它返回的字符串。每次都是全新的环境；到时间、被打断都会当场结束。 */
    fun eval(c: Context, script: String, timeoutMs: Long): String {
        val lease = open(c)
        try {
            if (script.length > OLD_LIMIT && !lease.box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT)) throw TooBig()
            return lease.isolate.evaluateJavaScriptAsync(script).get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) { throw Trouble("代码运行超过 ${timeoutMs / 1000} 秒（可能是死循环），已中止") }
        catch (_: InterruptedException) { Thread.currentThread().interrupt(); throw Trouble("已停止") }
        catch (e: ExecutionException) {
            when (val why = e.cause) {
                is MemoryLimitExceededException -> { lease.dead(); throw Trouble("代码用的内存太多（上限 128 MB），已中止") }
                is SandboxDeadException -> { lease.dead(); throw Trouble("隔离环境意外结束，可能是内存不够") }
                is EvaluationResultSizeLimitExceededException -> throw TooBig()
                else -> throw Trouble((why?.message ?: "代码没有跑起来").take(500))
            }
        } catch (e: IllegalStateException) { lease.dead(); throw Trouble("隔离环境已经关闭，请再试一次") }
        finally { lease.close() }
    }
}
