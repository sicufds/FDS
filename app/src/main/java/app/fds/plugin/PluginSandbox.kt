package app.fds.plugin

import android.content.Context
import androidx.javascriptengine.JavaScriptSandbox
import app.fds.core.isolation.JsBox
import java.util.concurrent.ExecutionException

/** 插件的运行环境：每次运行新开一个，停止时一起结束，写了死循环也停得下来。隔离本身见 [JsBox]。 */
internal class PluginSandbox private constructor(private val lease: JsBox.Lease) : PluginSession.Engine {
    override fun eval(code: String): String = try {
        lease.isolate.evaluateJavaScriptAsync(code).get()
    } catch (e: ExecutionException) {
        throw PluginSession.ScriptError(e.cause?.message ?: "运行环境意外结束")
    } catch (e: IllegalStateException) { throw PluginSession.ScriptError("运行环境已经关闭") }

    private val takesData = lease.box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_PROVIDE_CONSUME_ARRAY_BUFFER)
    override fun give(name: String, data: ByteArray) { if (!takesData) throw IllegalStateException(TOO_OLD); lease.isolate.provideNamedData(name, data) }

    override fun close() = lease.close()

    companion object {
        const val TOO_OLD = "手机的「Android System WebView」版本太旧，跑不了插件。请在应用商店更新它，再试一次。"

        /** 打不开就抛出异常，message 可以直接给用户看。 */
        fun open(c: Context): PluginSandbox {
            if (!JsBox.supported) throw IllegalStateException(TOO_OLD)
            val lease = JsBox.open(c)
            if (!lease.box.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_PROMISE_RETURN)) { lease.close(); throw IllegalStateException(TOO_OLD) }
            return PluginSandbox(lease)
        }

        fun boot(c: Context): String = c.assets.open("plugin-boot.js").use { it.readBytes().decodeToString() }
    }
}
