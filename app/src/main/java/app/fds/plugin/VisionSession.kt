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
        fun open(raw: ByteArray): Frame = throw IllegalStateException("这里不能读图")
        // 下面几样只有训练用
        val gym: VisionTrain.Gym get() = throw IllegalStateException(ModelRunner.MISSING)
        fun say(text: String) {}
        fun scratch(): java.io.File = throw IllegalStateException("这里不能训练")
        /** 缩到不超过 w × h，本来就小的原样给。 */
        fun shrink(raw: ByteArray, w: Int, h: Int): VisionTrain.Small = throw IllegalStateException("这里不能训练")
        /** 打开一个刚练好的模型用一下，用完关掉。 */
        fun <T> trying(file: java.io.File, block: (ModelRunner.Model) -> T): T = throw IllegalStateException("这里不能训练")
        /** 还剩百分之几的电，充着电算 100。 */
        fun battery() = 100
        /** 练的时候关了屏幕也别睡。 */
        fun awake(on: Boolean) {}
        fun encode(f: Frame): ByteArray = throw IllegalStateException("这里不能存图")
    }
    private class Batch(val templates: Map<String, VisionBatch.Template>) { @Volatile var shut = false }
    private val batches = ConcurrentHashMap<Int, Batch>()

    private val tracks = ConcurrentHashMap<Int, Trail>(); private val sets = ConcurrentHashMap<Int, VisionSet>()
    private class Trail(val t: VisionTracks) { var epoch = 0 }

    fun close() { batches.values.forEach { it.shut = true }; batches.clear(); tracks.clear(); sets.clear(); run = null; host.awake(false) }

    /** queued：脚本发来的时刻，算排队用。不认识的返回空。 */
    fun act(op: String, o: JsonObject, queued: Long = System.nanoTime()): JsonElement? = when (op) {
        "visionInfo" -> buildJsonObject { put("version", 1); put("features", buildJsonArray { for (f in listOf("batch", "detect", "track", "dataset", "train", "motion")) add(JsonPrimitive(f)) }); put("heads", JsonArray(listOf("class", "objectness", "xyxy").map { JsonPrimitive(it) })); put("module", "unknown")
            put("limits", buildJsonObject { put("jobs", VisionBatch.JOBS); put("samples", VisionBatch.SAMPLES); put("items", VisionBatch.HITS); put("templates", VisionBatch.TEMPLATES) }) }
        "visionBatchOpen" -> { val t = VisionBatch.templates(o["templates"])
            synchronized(batches) { if (batches.size >= OPEN) throw VisionError("LIMIT", "最多同时开 $OPEN 个。用完的先 await batch.close()"); val n = host.id(); batches[n] = Batch(t); buildJsonObject { put("id", n) } } }
        "visionBatchClose" -> { batches.remove(num(o, "batch"))?.shut = true; JsonNull }
        "visionBatchRun" -> run(o, queued)
        "visionDetect" -> detect(o, queued)
        "visionMotion" -> motion(o)
        "visionTrackOpen" -> { val t = VisionTracks(o["options"]); if (tracks.size >= OPEN) throw VisionError("LIMIT", "最多同时开 $OPEN 个。用完的先 await tr.close()"); val n = host.id(); tracks[n] = Trail(t); buildJsonObject { put("id", n) } }
        "visionTrackReset" -> { trail(o).t.reset(); JsonNull }
        "visionTrackClose" -> { tracks.remove(num(o, "tracker")); JsonNull }
        "visionTrackUpdate" -> track(o)
        "visionSetOpen" -> { val names = VisionSet.names((o["classes"] as? JsonArray ?: VisionBatch.arg("classes 写成名字的清单，比如 [\"猫\", \"狗\"]")).map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content })
            if (sets.size >= OPEN) throw VisionError("LIMIT", "最多同时开 $OPEN 个"); val s = VisionSet.open(host.folder((o["path"] as? JsonPrimitive)?.content.orEmpty()), names); val n = host.id(); sets[n] = s; buildJsonObject { put("id", n); put("count", s.count) } }
        "visionSetAdd" -> { val s = set(o); val f = host.shot(num(o, "id"))?.frame ?: host.picture(num(o, "id")) ?: throw VisionError("EXPIRED", "该帧已过期。请在取得画面后立即保存，或先用 cut 截取")
            val n = s.add(f, o["boxes"] as? JsonArray ?: VisionBatch.arg("标注框应为清单，没有目标时写 []"), host::encode); buildJsonObject { put("count", s.count); put("boxes", n); put("number", s.last) } }
        "visionSetList" -> buildJsonArray { for ((n, b) in set(o).numbers()) add(buildJsonObject { put("number", n); put("boxes", b) }) }
        "visionSetRead" -> { val s = set(o); val n = num(o, "number"); val id = host.decode(s.raw(n)); val f = host.picture(id)!!
            buildJsonObject { put("id", id); put("width", f.width); put("height", f.height); put("boxes", buildJsonArray { for (b in s.boxes(n, f.width, f.height)) add(buildJsonObject { put("x", Math.round((b.l + b.r) / 2)); put("y", Math.round((b.t + b.b) / 2)); put("box", JsonArray(listOf(b.l, b.t, b.r, b.b).map { JsonPrimitive(Math.round(it * 10) / 10.0) })); put("classId", b.kind); put("name", s.classes.getOrNull(b.kind) ?: "") }) }) } }
        "visionSetFix" -> { val f = host.picture(num(o, "id")) ?: throw VisionError("EXPIRED", "该图片已释放，请重新执行 set.read"); JsonPrimitive(set(o).fix(num(o, "number"), f, o["boxes"] as? JsonArray ?: VisionBatch.arg("框写成清单"))) }
        "visionSetRemove" -> { val s = set(o); s.remove(num(o, "number")); buildJsonObject { put("count", s.count) } }
        "visionSetTrain" -> train(o)
        "visionSetWatch" -> watchTraining()
        "visionSetPack" -> set(o).pack { host.stopped || Thread.interrupted() }.let { buildJsonObject { put("path", it.file.path.replace("/storage/emulated/0/", "/sdcard/")); put("train", it.train); put("val", it.check) } }
        else -> null
    }

    // ---- 在手机上练 ----

    private class Run(val set: VisionSet, val plan: VisionTrain.Plan, val train: Int, val check: List<Int>) { val began = System.nanoTime(); var told = 0; var early = ""; var asked = false }
    @Volatile private var run: Run? = null

    private fun train(o: JsonObject): JsonElement {
        if (run != null) throw VisionError("BUSY", "上一次尚未练完"); val s = set(o); val gym = host.gym; val (train, check) = s.split()
        if (host.battery() < 15) throw VisionError("LIMIT", "电量低于 15%，请充电后再训练")
        val first = host.open(s.raw(train[0])); val plan = VisionTrain.plan(o["options"], first.w, first.h, train.size); val file = host.scratch()
        host.awake(true)
        try { if (!plan.quiet) host.say("（正在准备 ${train.size} 张图）"); VisionTrain.write(file, s, train, plan, host::shrink) { host.stopped || Thread.interrupted() }; gym.start(file, VisionTrain.options(plan, s.classes.size)); run = Run(s, plan, train.size, check) }
        catch (e: Throwable) { host.awake(false); throw e } finally { file.delete() }
        return buildJsonObject { put("steps", plan.steps); put("width", plan.width); put("height", plan.height); put("train", train.size); put("val", check.size); val n = s.numbers().toMap(); put("trainBoxes", train.sumOf { n[it] ?: 0 }); put("valBoxes", check.sumOf { n[it] ?: 0 }) }
    }

    /** 等一秒，说练到哪了；练完就存好、打分。 */
    private fun watchTraining(): JsonElement {
        val r = run ?: throw VisionError("CLOSED", "没有在训练"); val gym = host.gym
        fun end() { run = null; host.awake(false) }
        try {
            val until = System.nanoTime() + 1_000_000_000L; var a = gym.look(); fun text(k: String) = (a[k] as? JsonPrimitive)?.content.orEmpty()
            while (text("state") == "run" && System.nanoTime() < until) { if (host.stopped) throw VisionError("CANCELLED", "已停止"); Thread.sleep(100); a = gym.look() }
            val step = text("step").toInt(); val seconds = text("seconds").toLong()
            when (text("state")) {
                "run" -> { val left = VisionTrain.left(step, r.plan.steps, seconds); val part = step * 10 / r.plan.steps
                    if (!r.asked) { r.early = if (r.plan.minutes > 0 && System.nanoTime() - r.began > r.plan.minutes * 60_000_000_000L) "到了 ${r.plan.minutes} 分钟" else if (host.battery() < 10) "电量低于 10%" else ""; if (r.early.isNotEmpty()) { r.asked = true; gym.finish() } }
                    if (!r.plan.quiet && part > r.told) { r.told = part; host.say("（练了 ${part * 10}%" + (left?.let { "，还要约 " + VisionTrain.words(it) } ?: "") + (if (text("hot") == "true") "，手机温度过高，正在等待降温" else "") + "）") }
                    return buildJsonObject { put("done", false); put("step", step); put("steps", r.plan.steps); put("percent", step * 100 / r.plan.steps); put("seconds", seconds); if (left != null) put("left", left); put("loss", text("loss").toDouble()); put("hot", text("hot") == "true") } }
                "done" -> { val to = r.set.model(); val part = java.io.File(to.path + ".part"); try { part.writeBytes(gym.take()); check(part.renameTo(to)) { "模型存不进去，手机空间可能不够" } } finally { part.delete() }
                    if (!r.plan.quiet) host.say("（训练完成，正在用未参与训练的 ${r.check.size} 张图片检验）"); val score = VisionTrain.Score()
                    host.trying(to) { m -> for (n in r.check) { if (host.stopped) throw VisionError("CANCELLED", "已停止"); val f = host.open(r.set.raw(n)); val opt = VisionDetect.options(null, bounds(f), m.inputs, m.outputs); val g = VisionDetect.Fit(opt.area, opt.width, opt.height)
                        score.add(VisionDetect.decode(host.infer(m, VisionDetect.prepare(f, opt, g)).first { it.name == opt.output }, opt, g).items, r.set.boxes(n, f.w, f.h)) } }
                    end(); return buildJsonObject { put("done", true); put("path", to.path.replace("/storage/emulated/0/", "/sdcard/")); put("classes", JsonArray(r.set.classes.map { JsonPrimitive(it) })); put("hit", score.hit); put("all", score.all); put("extra", score.extra); put("train", r.train); put("val", r.check.size); put("steps", step); put("seconds", seconds); if (r.early.isNotEmpty()) put("early", r.early) } }
                else -> throw VisionError("INTERNAL", "没有练成：" + text("why"))
            }
        } catch (e: Throwable) { end(); throw e }
    }

    private fun trail(o: JsonObject) = tracks[num(o, "tracker")] ?: throw VisionError("CLOSED", "该 tracker 已关闭")
    private fun set(o: JsonObject) = sets[num(o, "set")] ?: throw VisionError("CLOSED", "该 dataset 已不可用")

    /** 旧的一帧到新的一帧，画面整体挪了多少。只是拿两张图来比，不管现在屏幕上是什么。 */
    private fun motion(o: JsonObject): JsonElement {
        fun pic(k: String) = num(o, k).let { host.shot(it)?.frame ?: host.picture(it) } ?: throw VisionError("EXPIRED", "有一帧已过期，较早的帧请先用 cut 截取保留")
        val skip = (o["skip"] as? JsonArray).orEmpty().also { if (it.size > 20) VisionBatch.arg("skip 最多写 20 块") }.map { LiveDesk.area(it) ?: VisionBatch.arg("skip 写成 [[左, 上, 右, 下], …]") }
        val from = System.nanoTime(); val r = VisionMotion.find(pic("old"), pic("id"), LiveDesk.area(o["area"]), skip) { host.stopped }; val best = r.moves.firstOrNull()
        fun two(v: Double) = Math.round(v * 100) / 100.0
        return buildJsonObject { put("found", best != null && best.share >= .3); put("dx", two(best?.dx ?: 0.0)); put("dy", two(best?.dy ?: 0.0)); put("score", two(best?.share ?: 0.0)); put("points", r.blocks)
            put("others", buildJsonArray { for (m in r.moves.drop(1)) add(buildJsonObject { put("dx", two(m.dx)); put("dy", two(m.dy)); put("score", two(m.share)) }) }); put("ms", Math.round((System.nanoTime() - from) / 1e5) / 10.0) }
    }

    private fun detect(o: JsonObject, queued: Long): JsonElement {
        val from = System.nanoTime(); val m = host.model(num(o, "model")) ?: throw VisionError("MODEL_CLOSED", "模型已关闭")
        val id = num(o, "id"); val s = host.shot(id); val f = s?.frame ?: host.picture(id) ?: throw VisionError("EXPIRED", "该帧已过期。请在取得画面后立即使用，或先用 cut 截取")
        // 剪下来和读进来的图不会变，只有屏幕上的才要核对
        fun same() { if (host.stopped || Thread.interrupted()) throw VisionError("CANCELLED", "已停止"); if (s != null && host.epoch() != s.epoch) throw VisionError("CONTEXT", "画面的应用、大小或位置已变更，该帧无效，请取新的一帧") }
        val opt = VisionDetect.options(o["options"], bounds(f), m.inputs, m.outputs); val g = VisionDetect.Fit(opt.area, opt.width, opt.height); same()
        val x = VisionDetect.prepare(f, opt, g); val start = System.nanoTime()
        val got = host.infer(m, x).firstOrNull { it.name == opt.output } ?: throw VisionError("FORMAT", "模型未返回「${opt.output}」"); val done = System.nanoTime()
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
        val k = trail(o); val id = num(o, "id"); val s = host.shot(id) ?: throw VisionError("EXPIRED", "该帧已过期，且不支持截取或读取的图片")
        val of = num(o, "frameId"); if (of >= 0 && of != id) VisionBatch.arg("这些框是在另一帧上找到的")
        val seen = VisionTracks.seen(o["items"]); val shift = (o["shift"] as? JsonArray).let { l -> if (o["shift"] == null || o["shift"] is JsonNull) listOf(0.0, 0.0) else if (l == null || l.size != 2) VisionBatch.arg("shift 写成 [横, 竖]") else l.map { VisionTracks.number(it, "shift", -20_000.0, 20_000.0, 0.0) } }
        val ahead = VisionTracks.number(o["predictMs"], "predictMs", 0.0, 350.0, 0.0)
        if (host.stopped) throw VisionError("CANCELLED", "已停止"); if (host.epoch() != s.epoch) throw VisionError("CONTEXT", "画面的应用、大小或位置已变更，该帧无效，请取新的一帧")
        if (k.epoch != s.epoch) { k.t.reset(); k.epoch = s.epoch }
        val at = s.at / 1e6; val l = k.t.update(at, bounds(s.frame), seen, shift[0], shift[1], ahead)
        // 对外的时刻都用插件的那个钟
        val base = host.moment(s.at) - at
        return buildJsonObject { put("frameId", id); put("epoch", s.epoch); put("timestamp", host.moment(s.at)); put("bounds", box(bounds(s.frame)))
            put("tracks", JsonArray(l.map { t -> JsonObject((t as JsonObject) + ("lastSeen" to JsonPrimitive(Math.round(((t["lastSeen"] as JsonPrimitive).content.toDouble() + base) * 10) / 10.0))) })) }
    }

    private fun num(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.intOrNull ?: -1

    private fun run(o: JsonObject, queued: Long): JsonElement {
        val from = System.nanoTime(); val b = batches[num(o, "batch")] ?: throw VisionError("CLOSED", "该 batch 已关闭")
        val id = num(o, "id"); val s = host.shot(id) ?: throw VisionError("EXPIRED", "该帧已过期，且不支持截取或读取的图片。请在取得画面后立即使用")
        fun alive() { if (host.stopped || Thread.interrupted()) throw VisionError("CANCELLED", "已停止"); if (b.shut) throw VisionError("CLOSED", "该 batch 已关闭") }
        fun same() { alive(); if (host.epoch() != s.epoch) throw VisionError("CONTEXT", "画面的应用、大小或位置已变更，该帧无效，请取新的一帧") }
        val f = s.frame; val bounds = bounds(f); val jobs = VisionBatch.jobs(o["jobs"], bounds, b.templates); same()
        val start = System.nanoTime(); val results = VisionBatch.run(f, jobs, ::alive); val done = System.nanoTime()
        // 算的这一会儿画面换了：算好的也不交出去
        same()
        val now = System.nanoTime(); fun ms(n: Long) = Math.round(n / 1e4) / 100.0
        return buildJsonObject {
            put("frameId", id); put("epoch", s.epoch); put("timestamp", host.moment(s.at)); put("bounds", box(bounds)); put("ageMs", ms(now - s.at))
            put("timing", buildJsonObject { put("queueMs", ms(from - queued)); put("preMs", ms(start - from)); put("runMs", ms(done - start)); put("postMs", ms(now - done)); put("nativeMs", ms(now - queued)) })
            put("results", results)
        }.also { if (it.toString().length > REPLY) throw VisionError("LIMIT", "结果过长，分成几批算") }
    }

    companion object {
        const val OPEN = 2
        /** 送回脚本的长度有上限，超过会被截断，所以先挡下来。 */
        private const val REPLY = 240_000
        fun bounds(f: Frame) = Frame.Area(f.ox, f.oy, f.ox + f.width, f.oy + f.height)
        fun box(a: Frame.Area) = buildJsonArray { for (v in listOf(a.left, a.top, a.right, a.bottom)) add(JsonPrimitive(v)) }
    }
}
