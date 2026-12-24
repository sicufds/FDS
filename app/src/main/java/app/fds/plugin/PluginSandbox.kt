package app.fds.plugin

import android.content.Context
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.JavaScriptIsolate
import androidx.javascriptengine.JavaScriptSandbox
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * 安卓官方的 JavaScript 隔离环境（androidx.javascriptengine）：代码在系统 WebView 提供的隔离进程里跑，
 * 没有 FDS 的文件和权限，不能联网。每次运行新开一个，停止时整个进程一起结束，写了死循环也停得下来。
 */
internal class PluginSandbox private constructor(private val box: JavaScriptSandbox, private val isolate: JavaScriptIsolate) : PluginSession.Engine {
    @Volatile private var closed = false

    override fun eval(code: String): String = try {
        isolate.evaluateJavaScriptAsync(code).get()
    } catch (e: ExecutionException) {
        throw PluginSession.ScriptError(e.cause?.message ?: "运行环境意外结束")
    } catch (e: IllegalStateException) { throw PluginSession.ScriptError("运行环境已经关闭") }

    private val takesData = box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_PROVIDE_CONSUME_ARRAY_BUFFER)
    override fun give(name: String, data: ByteArray) { if (!takesData) throw IllegalStateException(TOO_OLD); isolate.provideNamedData(name, data) }

    override fun close() {
        if (closed) return
        closed = true
        try { isolate.close() } catch (_: Exception) { }
        try { box.close() } catch (_: Exception) { }
    }

    companion object {
        private const val HEAP = 128L * 1024 * 1024
        const val TOO_OLD = "手机的「Android System WebView」版本太旧，跑不了插件。请在应用商店更新它，再试一次。"

        /** 打不开就抛出异常，message 可以直接给用户看。 */
        fun open(c: Context): PluginSandbox {
            if (!JavaScriptSandbox.isSupported()) throw IllegalStateException(TOO_OLD)
            val box = try { JavaScriptSandbox.createConnectedInstanceAsync(c.applicationContext).get(20, TimeUnit.SECONDS) }
                catch (_: Exception) { throw IllegalStateException("插件的运行环境没有启动，请再试一次。还不行就更新「Android System WebView」。") }
            return try {
                if (!box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_PROMISE_RETURN)) throw IllegalStateException(TOO_OLD)
                val p = IsolateStartupParameters()
                if (box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE)) p.maxHeapSizeBytes = HEAP
                PluginSandbox(box, box.createIsolate(p))
            } catch (e: Exception) { box.close(); throw e }
        }

        fun boot(c: Context): String = c.assets.open("plugin-boot.js").use { it.readBytes().decodeToString() }
    }
}
