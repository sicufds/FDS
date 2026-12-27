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
        /** 剪下来或读进来的图。 */
        fun picture(id: Int): Frame? = null
        fun model(id: Int): ModelRunner.Model? = null
        fun infer(m: ModelRunner.Model, x: TensorIn): List<ModelRunner.Out> = throw IllegalStateException(ModelRunner.MISSING)
        /** 用户同意之后，能往里存训练图的文件夹。 */
        fun folder(path: String): java.io.File = throw IllegalStateException("这里不能存图")
        /** 读回一张存过的图，返回编号。 */
        fun decode(raw: ByteArray): Int = throw IllegalStateException("这里不能读图")
        fun encode(f: Frame): ByteArray = throw IllegalStateException("这里不能存图")
    }
    private class Batch(val templates: Map<String, VisionBatch.Template>) { @Volatile var shut = false }
    private val batches = ConcurrentHashMap<Int, Batch>()

    private val tracks = ConcurrentHashMap<Int, Trail>(); private val sets = ConcurrentHashMap<Int, VisionSet>()
    private class Trail(val t: VisionTracks) { var epoch = 0 }

    fun close() { batches.values.forEach { it.shut = true }; batches.clear(); tracks.clear(); sets.clear() }

    /** queued：脚本发来的时刻，算排队用。不认识的返回空。 */
    fun act(op: String, o: JsonObject, queued: Long = System.nanoTime()): JsonElement? = when (op) {
        "visionInfo" -> buildJsonObject { put("version", 1); put("features", buildJsonArray { for (f in listOf("batch", "detect", "track", "dataset")) add(JsonPrimitive(f)) }); put("heads", JsonArray(listOf("class", "objectness", "xyxy").map { JsonPrimitive(it) })); put("module", "unknown")
            put("limits", buildJsonObject { put("jobs", VisionBatch.JOBS); put("samples", VisionBatch.SAMPLES); put("items", VisionBatch.HITS); put("templates", VisionBatch.TEMPLATES) }) }
        "visionBatchOpen" -> { val t = VisionBatch.templates(o["templates"])
            synchronized(batches) { if (batches.size >= OPEN) throw VisionError("LIMIT", "最多同时开 $OPEN 个。用完的先 await batch.close()"); val n = host.id(); batches[n] = Batch(t); buildJsonObject { put("id", n) } } }
        "visionBatchClose" -> { batches.remove(num(o, "batch"))?.shut = true; JsonNull }
        "visionBatchRun" -> run(o, queued)
        "visionDetect" -> detect(o, queued)
        "visionTrackOpen" -> { val t = VisionTracks(o["options"]); if (tracks.size >= OPEN) throw VisionError("LIMIT", "最多同时开 $OPEN 个。用完的先 await tr.close()"); val n = host.id(); tracks[n] = Trail(t); buildJsonObject { put("id", n) } }
        "visionTrackReset" -> { trail(o).t.reset(); JsonNull }
        "visionTrackClose" -> { tracks.remove(num(o, "tracker")); JsonNull }
        "visionTrackUpdate" -> track(o)
        "visionSetOpen" -> { val names = VisionSet.names((o["classes"] as? JsonArray ?: VisionBatch.arg("classes 写成名字的清单，比如 [\"猫\", \"狗\"]")).map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content })
            if (sets.size >= OPEN) throw VisionError("LIMIT", "最多同时开 $OPEN 个"); val s = VisionSet.open(host.folder((o["path"] as? JsonPrimitive)?.content.orEmpty()), names); val n = host.id(); sets[n] = s; buildJsonObject { put("id", n); put("count", s.count) } }
        "visionSetAdd" -> { val s = set(o); val f = host.shot(num(o, "id"))?.frame ?: host.picture(num(o, "id")) ?: throw VisionError("EXPIRED", "这一帧太旧，已经丢掉了。拿到画面就马上存，或者先用 cut 剪下来")
            val n = s.add(f, o["boxes"] as? JsonArray ?: VisionBatch.arg("框写成清单，这张里什么都没有就写 []"), host::encode); buildJsonObject { put("count", s.count); put("boxes", n); put("number", s.last) } }
        "visionSetList" -> buildJsonArray { for ((n, b) in set(o).numbers()) add(buildJsonObject { put("number", n); put("boxes", b) }) }
        "visionSetRead" -> { val s = set(o); val n = num(o, "number"); val id = host.decode(s.raw(n)); val f = host.picture(id)!!
            buildJsonObject { put("id", id); put("width", f.width); put("height", f.height); put("boxes", buildJsonArray { for (b in s.boxes(n, f.width, f.height)) add(buildJsonObject { put("x", Math.round((b.l + b.r) / 2)); put("y", Math.round((b.t + b.b) / 2)); put("box", JsonArray(listOf(b.l, b.t, b.r, b.b).map { JsonPrimitive(Math.round(it * 10) / 10.0) })); put("classId", b.kind); put("name", s.classes.getOrNull(b.kind) ?: "") }) }) } }
        "visionSetFix" -> { val f = host.picture(num(o, "id")) ?: throw VisionError("EXPIRED", "这张图已经丢掉了，重新 set.read 一次"); JsonPrimitive(set(o).fix(num(o, "number"), f, o["boxes"] as? JsonArray ?: VisionBatch.arg("框写成清单"))) }
        "visionSetRemove" -> { val s = set(o); s.remove(num(o, "number")); buildJsonObject { put("count", s.count) } }
        "visionSetPack" -> set(o).pack { host.stopped || Thread.interrupted() }.let { buildJsonObject { put("path", it.file.path.replace("/storage/emulated/0/", "/sdcard/")); put("train", it.train); put("val", it.check) } }
        else -> null
    }

    private fun trail(o: JsonObject) = tracks[num(o, "tracker")] ?: throw VisionError("CLOSED", "这个 tracker 已经关掉了")
    private fun set(o: JsonObject) = sets[num(o, "set")] ?: throw VisionError("CLOSED", "这个 dataset 不能用了")

    private fun detect(o: JsonObject, queued: Long): JsonElement {
        val from = System.nanoTime(); val m = host.model(num(o, "model")) ?: throw VisionError("MODEL_CLOSED", "模型已经关闭")
        val id = num(o, "id"); val s = host.shot(id); val f = s?.frame ?: host.picture(id) ?: throw VisionError("EXPIRED", "这一帧太旧，已经丢掉了。拿到画面就马上用，或者先用 cut 剪下来")
        // 剪下来和读进来的图不会变，只有屏幕上的才要核对
        fun same() { if (host.stopped || Thread.interrupted()) throw VisionError("CANCELLED", "已停止"); if (s != null && host.epoch() != s.epoch) throw VisionError("CONTEXT", "画面已经换了应用、大小或位置，这一帧不作数了。取新的一帧再算") }
        val opt = VisionDetect.options(o["options"], bounds(f), m.inputs, m.outputs); val g = VisionDetect.Fit(opt.area, opt.width, opt.height); same()
        val x = VisionDetect.prepare(f, opt, g); val start = System.nanoTime()
        val got = host.infer(m, x).firstOrNull { it.name == opt.output } ?: throw VisionError("FORMAT", "模型没有给出「${opt.output}」"); val done = System.nanoTime()
        val found = VisionDetect.decode(got, opt, g) { if (host.stopped) throw VisionError("CANCELLED", "已停止") }; same()
        val now = System.nanoTime(); fun ms(n: Long) = Math.round(n / 1e4) / 100.0
        return buildJsonObject {
            put("frameId", id); if (s != null) { put("epoch", s.epoch); put("timestamp", host.moment(s.at)); put("ageMs", ms(now - s.at)) }; put("bounds", box(bounds(f)))
            // 准备输入是送进去的时候才做的，算在 run 里
            put("timing", buildJsonObject { put("queueMs", ms(from - queued)); put("preMs", ms(start - from)); put("runMs", ms(done - start)); put("postMs", ms(now - done)); put("nativeMs", ms(now - queued)) })
            put("transform", buildJsonObject { put("area", box(g.area)); put("resized", ints(g.rw, g.rh)); put("padding", ints(g.px, g.py, g.w - g.rw - g.px, g.h - g.rh - g.py)) })
            put("items", VisionDetect.json(found)); put("truncated", found.truncated)
        }
    }
    private fun ints(vararg v: Int) = JsonArray(v.map { JsonPrimitive(it) })

    private fun track(o: JsonObject): JsonElement {
        val k = trail(o); val id = num(o, "id"); val s = host.shot(id) ?: throw VisionError("EXPIRED", "这一帧太旧，已经丢掉了；也不能用剪下来或读进来的图")
        val of = num(o, "frameId"); if (of >= 0 && of != id) VisionBatch.arg("这些框是在另一帧上找到的")
        val seen = VisionTracks.seen(o["items"]); val shift = (o["shift"] as? JsonArray).let { l -> if (o["shift"] == null || o["shift"] is JsonNull) listOf(0.0, 0.0) else if (l == null || l.size != 2) VisionBatch.arg("shift 写成 [横, 竖]") else l.map { VisionTracks.number(it, "shift", -20_000.0, 20_000.0, 0.0) } }
        val ahead = VisionTracks.number(o["predictMs"], "predictMs", 0.0, 350.0, 0.0)
        if (host.stopped) throw VisionError("CANCELLED", "已停止"); if (host.epoch() != s.epoch) throw VisionError("CONTEXT", "画面已经换了应用、大小或位置，这一帧不作数了。取新的一帧再算")
        if (k.epoch != s.epoch) { k.t.reset(); k.epoch = s.epoch }
        val at = s.at / 1e6; val l = k.t.update(at, bounds(s.frame), seen, shift[0], shift[1], ahead)
        // 对外的时刻都用插件的那个钟
        val base = host.moment(s.at) - at
        return buildJsonObject { put("frameId", id); put("epoch", s.epoch); put("timestamp", host.moment(s.at)); put("bounds", box(bounds(s.frame)))
            put("tracks", JsonArray(l.map { t -> JsonObject((t as JsonObject) + ("lastSeen" to JsonPrimitive(Math.round(((t["lastSeen"] as JsonPrimitive).content.toDouble() + base) * 10) / 10.0))) })) }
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
