package app.fds.plugin

import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** 插件一次运行里的批量看图：管编号、核对画面还作不作数，算的部分在 [VisionBatch]。 */
internal class VisionSession(private val host: Host) {
    /** 从屏幕取来的一帧。epoch：画面换了应用、大小、位置或重新开始看，就换一个号。 */
    class Shot(val frame: Frame, val epoch: Int, val at: Long)
    interface Host {
        val stopped: Boolean
        /** 只给刚从屏幕取来、还没丢掉的帧，不给剪下来或从文件读的图。 */
        fun shot(id: Int): Shot?
        /** 现在画面的号；现在不能看（换到了受保护的页面、没在看屏幕）是 0。 */
        fun epoch(): Int
        /** 插件用的那个钟，毫秒。 */
        fun moment(at: Long): Double
        fun id(): Int
    }
    private class Batch(val templates: Map<String, VisionBatch.Template>) { @Volatile var shut = false }
    private val batches = ConcurrentHashMap<Int, Batch>()

    fun close() { batches.values.forEach { it.shut = true }; batches.clear() }

    /** queued：脚本发来的时刻，算排队用。不认识的返回空。 */
    fun act(op: String, o: JsonObject, queued: Long = System.nanoTime()): JsonElement? = when (op) {
        "visionInfo" -> buildJsonObject { put("version", 1); put("features", buildJsonArray { add(JsonPrimitive("batch")) }); put("heads", JsonArray(emptyList())); put("module", "unknown")
            put("limits", buildJsonObject { put("jobs", VisionBatch.JOBS); put("samples", VisionBatch.SAMPLES); put("items", VisionBatch.HITS); put("templates", VisionBatch.TEMPLATES) }) }
        "visionBatchOpen" -> { val t = VisionBatch.templates(o["templates"])
            synchronized(batches) { if (batches.size >= OPEN) throw VisionError("LIMIT", "最多同时开 $OPEN 个。用完的先 await batch.close()"); val n = host.id(); batches[n] = Batch(t); buildJsonObject { put("id", n) } } }
        "visionBatchClose" -> { batches.remove(num(o, "batch"))?.shut = true; JsonNull }
        "visionBatchRun" -> run(o, queued)
        else -> null
    }

    private fun num(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.intOrNull ?: -1

    private fun run(o: JsonObject, queued: Long): JsonElement {
        val from = System.nanoTime(); val b = batches[num(o, "batch")] ?: throw VisionError("CLOSED", "这个 batch 已经关掉了")
        val id = num(o, "id"); val s = host.shot(id) ?: throw VisionError("EXPIRED", "这一帧太旧，已经丢掉了；也不能用剪下来或读进来的图。拿到画面就马上用")
        fun alive() { if (host.stopped || Thread.interrupted()) throw VisionError("CANCELLED", "已停止"); if (b.shut) throw VisionError("CLOSED", "这个 batch 已经关掉了") }
        fun same() { alive(); if (host.epoch() != s.epoch) throw VisionError("CONTEXT", "画面已经换了应用、大小或位置，这一帧不作数了。取新的一帧再算") }
        val f = s.frame; val bounds = bounds(f); val jobs = VisionBatch.jobs(o["jobs"], bounds, b.templates); same()
        val start = System.nanoTime(); val results = VisionBatch.run(f, jobs, ::alive); val done = System.nanoTime()
        // 算的这一会儿画面换了：算好的也不交出去
        same()
        val now = System.nanoTime(); fun ms(n: Long) = Math.round(n / 1e4) / 100.0
        return buildJsonObject {
            put("frameId", id); put("epoch", s.epoch); put("timestamp", host.moment(s.at)); put("bounds", box(bounds)); put("ageMs", ms(now - s.at))
            put("timing", buildJsonObject { put("queueMs", ms(from - queued)); put("preMs", ms(start - from)); put("runMs", ms(done - start)); put("postMs", ms(now - done)); put("nativeMs", ms(now - queued)) })
            put("results", results)
        }.also { if (it.toString().length > REPLY) throw VisionError("LIMIT", "结果太长，分成几批算") }
    }

    companion object {
        const val OPEN = 2
        /** 送回脚本的长度有上限，超过会被截断，所以先挡下来。 */
        private const val REPLY = 240_000
        fun bounds(f: Frame) = Frame.Area(f.ox, f.oy, f.ox + f.width, f.oy + f.height)
        fun box(a: Frame.Area) = buildJsonArray { for (v in listOf(a.left, a.top, a.right, a.bottom)) add(JsonPrimitive(v)) }
    }
}
