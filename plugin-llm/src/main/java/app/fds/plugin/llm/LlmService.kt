package app.fds.plugin.llm

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import org.nehuatl.llamacpp.LlamaHelper

/**
 * 本地模型服务。协议（Message.what）：
 * 1 LOAD  data.uri=模型的 content:// 地址（FDS 临时授权读）  → 回 ok / err
 * 2 GEN   data.prompt=完整提示                               → 回 text / err
 * 3 STOP  立刻停止正在生成的这一次
 * 4 UNLOAD 释放内存
 * 5 TRAIN 更新独立偏好分类器。只接收数值，不联网，不保存训练数据。
 */
class LlmService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val events = MutableSharedFlow<LlamaHelper.LLMEvent>(extraBufferCapacity = 1024, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    @Volatile private var helper: LlamaHelper? = null
    @Volatile private var loaded: String? = null
    @Volatile private var stop = false

    private val handler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            val reply = msg.replyTo
            val data = msg.data ?: Bundle()
            val what = msg.what
            when (what) {
                3 -> { stop = true; try { helper?.stopPrediction() } catch (e: Throwable) { } }
                1, 2, 4, 5 -> worker.execute {
                    val out = Bundle()
                    try {
                        when (what) {
                            1 -> { load(data.getString("uri") ?: error("缺少模型地址")); out.putBoolean("ok", true) }
                            2 -> out.putString("text", gen(data.getString("prompt") ?: ""))
                            4 -> { unload(); out.putBoolean("ok", true) }
                            5 -> out.putFloatArray("weights", PreferenceTrainer.update(
                                requireNotNull(data.getFloatArray("features")),
                                requireNotNull(data.getFloatArray("weights")), data.getInt("label", -1)))
                        }
                    } catch (e: Throwable) { out.putString("err", e.message ?: e.javaClass.simpleName) }
                    try { reply?.send(Message.obtain(null, what).also { it.data = out }) } catch (e: Throwable) { }
                }
            }
        }
    }
    private val messenger = Messenger(handler)

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun load(uri: String) {
        if (loaded == uri && helper != null) return
        unload()
        val h = LlamaHelper(contentResolver, scope, events)
        val latch = CountDownLatch(1)
        h.load(uri, 4096) { _ -> latch.countDown() }
        if (!latch.await(240, TimeUnit.SECONDS)) { try { h.abort() } catch (e: Throwable) { }; error("加载模型超时（模型太大或手机内存不够）") }
        helper = h; loaded = uri
    }

    private fun gen(full: String): String {
        val h = helper ?: error("模型还没加载")
        stop = false
        val result = CompletableFuture<String>()
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            events.collect { e ->
                when (e) {
                    is LlamaHelper.LLMEvent.Done -> result.complete(e.fullText)
                    is LlamaHelper.LLMEvent.Error -> result.completeExceptionally(RuntimeException(e.message))
                    else -> {}
                }
            }
        }
        try {
            h.predict(full)
            val t0 = System.currentTimeMillis()
            while (true) {
                if (stop) error("已中断")
                try { return result.get(400, TimeUnit.MILLISECONDS) } catch (e: java.util.concurrent.TimeoutException) {
                    if (System.currentTimeMillis() - t0 > 300_000L) { try { h.stopPrediction() } catch (x: Throwable) { }; error("本地模型回答超时") }
                }
            }
        } finally { job.cancel() }
    }

    private fun unload() {
        try { helper?.abort(); helper?.release() } catch (e: Throwable) { }
        helper = null; loaded = null
    }

    override fun onDestroy() { unload(); worker.shutdownNow(); super.onDestroy() }
}
