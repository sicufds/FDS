package app.fds.plugin

import app.fds.BridgeForeground
import app.fds.CageRuntime
import app.fds.core.cage.CageGate
import app.fds.core.cage.NotificationFrame
import app.fds.core.kernel.SelfGuard
import app.fds.tools.screen.FdsAccessibilityService
import app.fds.tools.screen.HeldFingers
import app.fds.tools.screen.PairingScreenGuard
import app.fds.tools.screen.ScreenPrivacy
import app.fds.tools.screen.Strokes
import kotlin.math.max
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

/**
 * 插件一次运行里的画面和图片。像素都留在这边，插件只拿到编号和算好的结果；要原始像素时再整块送过去。
 *
 * 一帧能不能交出去：前面的应用要受同一套权限管（级别、名单、禁令，没同意过的先问），
 * 金融应用、系统设置、FDS 自己的页面、锁屏、露出通知的画面一律不给。换到这些页面时插件会等着，换回来接着给。
 */
internal class LiveDesk(val subject: String, private val out: Hands) {
    /** 画面之外的事：问用户、送数据、显示文字。 */
    interface Hands {
        val stopped: Boolean
        fun open(scale: Float): LiveScreen
        /** 按这个插件的权限判断一次，不执行。 */
        fun verdict(tool: String): CageGate.Decision
        fun step(tool: String, args: JsonObject): Pair<Boolean, String>
        fun give(name: String, data: ByteArray)
        fun say(text: String)
        /** 在这个插件的权限范围里判断应用能不能看。 */
        fun <T> within(block: () -> T): T
        /** 用户的手按下、松开时告诉插件，随时会来。 */
        fun hand(json: String) {}
        val context: android.content.Context? get() = null
        /** 请用户在这一帧上标框。返回空 = 跳过。 */
        fun mark(f: Frame, names: List<String>, start: List<Marks.Box>): List<Marks.Box>? = throw IllegalStateException("这里不能标框")
        /** 请用户在系统的选择器里选文件，复制进 into。返回空 = 没有选。 */
        fun pick(mime: String, many: Boolean, into: java.io.File): List<java.io.File> = throw IllegalStateException("这里不能选文件")
        /** 运行模型的模块；没下载时抛出说明。 */
        fun models(): ModelRunner = throw IllegalStateException(ModelRunner.MISSING)
    }
    private class No(message: String) : Exception(message)

    private var live: LiveScreen? = null
    /** 取画面和做别的事在不同的线程上。 */
    private val frames: MutableMap<Int, Frame> = java.util.Collections.synchronizedMap(object : LinkedHashMap<Int, Frame>() { override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, Frame>?) = size > FRAMES })
    /** 每一帧属于哪个画面、什么时候的。帧丢了，这里留着也没用，多留几个不碍事。 */
    private val stamps: MutableMap<Int, Pair<Int, Long>> = java.util.Collections.synchronizedMap(object : LinkedHashMap<Int, Pair<Int, Long>>() { override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, Pair<Int, Long>>?) = size > FRAMES * 2 })
    private val epochs = java.util.concurrent.atomic.AtomicInteger()
    private val vision = VisionSession(object : VisionSession.Host {
        override val stopped get() = out.stopped
        override fun shot(id: Int): VisionSession.Shot? { val f = frames[id] ?: return null; val (e, t) = stamps[id] ?: return null; return VisionSession.Shot(f, e, t) }
        // 窗口刚有动静时，等盯着的线程看清楚再回答
        override fun epoch(): Int { val end = System.nanoTime() + 150_000_000L
            while (live != null && !out.stopped) { val v = seen; if (v != null && v.change == BridgeForeground.generation()) return if (v.look === Look.Clear) v.epoch else 0; if (System.nanoTime() > end) return 0; Thread.sleep(3) }
            return 0 }
        override fun moment(at: Long) = this@LiveDesk.moment(at)
        override fun id() = next.incrementAndGet()
        override fun picture(id: Int) = this@LiveDesk.picture(id)
        override fun model(id: Int) = models[id]
        override fun infer(m: ModelRunner.Model, x: TensorIn) = out.models().run(m, listOf(x))
        override fun folder(path: String): java.io.File { folder = null; step("fs.dataset_open", buildJsonObject { put("path", real(path)) }); return folder.also { folder = null } ?: throw No("文件夹没有打开") }
        override fun decode(raw: ByteArray) = keep(open(raw))
        override fun open(raw: ByteArray): Frame { val b = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: throw No("有一张图坏了"); val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height); for (i in px.indices) px[i] = Frame.flip(px[i]) or (255 shl 24)
            return Frame(b.width, b.height, px).also { b.recycle() } }
        override val gym get() = out.models().gym
        override fun say(text: String) = out.say(text)
        override fun scratch() = java.io.File.createTempFile("fds-train-", ".bin", (out.context ?: throw No("这里不能训练")).cacheDir)
        override fun shrink(raw: ByteArray, w: Int, h: Int): VisionTrain.Small { val b = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: throw No("有一张图坏了"); val k = minOf(w.toFloat() / b.width, h.toFloat() / b.height); if (k >= 1) return VisionTrain.Small(raw, b.width, b.height).also { b.recycle() }
            val s = android.graphics.Bitmap.createScaledBitmap(b, maxOf(1, Math.round(b.width * k)), maxOf(1, Math.round(b.height * k)), true); try { return VisionTrain.Small(java.io.ByteArrayOutputStream().also { s.compress(android.graphics.Bitmap.CompressFormat.JPEG, 93, it) }.toByteArray(), s.width, s.height) } finally { if (s !== b) s.recycle(); b.recycle() } }
        override fun <T> trying(file: java.io.File, block: (ModelRunner.Model) -> T): T { val r = out.models(); val m = android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { r.open(it, file.length(), "", 0) }; try { return block(m) } finally { r.drop(m) } }
        override fun battery(): Int { val b = out.context?.getSystemService(android.os.BatteryManager::class.java) ?: return 100; return if (b.isCharging) 100 else b.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 } ?: 100 }
        override fun awake(on: Boolean) { if (on) { if (lock == null) lock = try { out.context?.getSystemService(android.os.PowerManager::class.java)?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "fds:train")?.apply { setReferenceCounted(false); acquire(10 * 60 * 60_000L) } } catch (_: Exception) { null } }
            else { try { lock?.release() } catch (_: Exception) { }; lock = null } }
        override fun encode(f: Frame): ByteArray { val b = android.graphics.Bitmap.createBitmap(IntArray(f.w * f.h) { Frame.flip(f.px[it]) or (255 shl 24) }, f.w, f.h, android.graphics.Bitmap.Config.ARGB_8888)
            try { return java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray() } finally { b.recycle() } }
    })
    val files = PluginFiles(object : PluginFiles.Host {
        override val stopped get() = out.stopped
        override fun step(tool: String, args: JsonObject) = this@LiveDesk.step(tool, args)
        override fun pick(mime: String, many: Boolean, into: java.io.File) = out.pick(mime, many, into)
        override fun cache() = (out.context ?: throw No("这里不能用")).cacheDir
        override fun real(path: String) = LiveDesk.real(path)
    })
    /** 训练时关着屏幕也接着算。 */
    @Volatile private var lock: android.os.PowerManager.WakeLock? = null
    private val pictures = HashMap<Int, Frame>(); private var kept = 0L
    private val next = java.util.concurrent.atomic.AtomicInteger(); private var given = 0; private val born = System.nanoTime()
    @Volatile private var allowed: Set<String> = emptySet()

    /** 用户同意过连续看的应用，只在这次运行里有效。 */
    fun allow(apps: Set<String>) { allowed = allowed + apps }
    fun picture(id: Int): Frame? = synchronized(pictures) { pictures[id] }
    fun keep(f: Frame): Int = synchronized(pictures) {
        if (pictures.size >= PICTURES || kept + f.px.size > PIXELS) throw No("留着的图太多了。用完的图调用 drop() 丢掉")
        kept += f.px.size; val n = next.incrementAndGet(); pictures[n] = f; n }

    /** 用户同意之后打开的模型文件，马上就用掉。 */
    @Volatile private var file: Pair<android.os.ParcelFileDescriptor, Long>? = null
    fun handOver(f: android.os.ParcelFileDescriptor, size: Long) { file?.first?.close(); file = f to size }
    private val models = java.util.concurrent.ConcurrentHashMap<Int, ModelRunner.Model>()
    /** 用户同意之后，用来攒训练图的文件夹，马上就用掉。只由 [DatasetOpenTool] 调用。 */
    @Volatile private var folder: java.io.File? = null
    fun folder(f: java.io.File) { folder = f }

    fun close() { letGo("插件已经结束"); quit(); vision.close(); files.close(); guard?.interrupt(); live?.close(); file?.first?.close(); file = null; synchronized(pictures) { pictures.clear() }; frames.clear() }

    fun run(o: JsonObject, queued: Long = System.nanoTime()): Pair<Boolean, String> = try { true to (o.text("op").takeIf { it.startsWith("vision") }?.let { vision.act(it, o, queued) } ?: o.text("op").takeIf { it.startsWith("file") }?.let { files.act(it, o) } ?: act(o)).toString() } catch (e: No) { false to e.message.orEmpty() }
        catch (e: IllegalArgumentException) { false to (e.message ?: "写法不对") } catch (e: IllegalStateException) { false to (e.message ?: "没有成功") }
        catch (e: app.fds.core.tool.ToolException) { false to e.message } catch (_: java.io.IOException) { false to "文件没有读写成功，手机空间可能不够" }

    private fun act(o: JsonObject): JsonElement {
        val id = o.int("id")
        fun shot() = frames[id] ?: picture(id) ?: throw No("这一帧太旧，已经丢掉了。要留着用，先用 cut 剪下来")
        val area = area(o["area"])
        return when (val op = o.text("op")) {
            "open" -> { val s = (o["scale"] as? JsonPrimitive)?.doubleOrNull?.toFloat() ?: 0f; if (s != 0f && s !in 1f..8f) throw No("scale 要写 1 到 8")
                live?.close(); last = 0; live = out.open(if (s == 0f) 0f else s); look(); JsonObject(emptyMap()) }
            "next" -> frame()
            "close" -> { guard?.interrupt(); guard = null; live?.close(); live = null; seen = null; JsonNull }
            "color" -> shot().color(o.int("x"), o.int("y")).let { if (it < 0) JsonNull else JsonPrimitive(hex(it)) }
            "find" -> hits(shot().find(colour(o.text("color")), o.int("near", 24).coerceIn(0, 255), area, o.int("min", 16).coerceAtLeast(1), o.int("limit", 100).coerceIn(1, 2000)), false)
            "match" -> { val f = shot(); val p = o.int("picture").let { frames[it] ?: picture(it) } ?: throw No("要找的图不见了"); val like = ((o["like"] as? JsonPrimitive)?.doubleOrNull ?: 0.9).toFloat(); if (like !in 0.5f..1f) throw No("like 要写 0.5 到 1，越大要求越像")
                hits(f.match(p.like(f) ?: throw No("这张图是在缩得更小的画面上剪的，看屏幕时用同样的 scale"), like, area, o.int("limit", 20).coerceIn(1, 200)), true) }
            "changed" -> JsonPrimitive(shot().changed(o.int("old").let { frames[it] ?: picture(it) } ?: throw No("用来比较的那一帧太旧，已经丢掉了。先用 cut 剪下来"), area))
            "pixels" -> { val f = shot(); val w = o.int("width", area?.let { ((it.right - it.left) / f.scale).toInt() } ?: f.w); val h = o.int("height", area?.let { ((it.bottom - it.top) / f.scale).toInt() } ?: f.h)
                if (w < 1 || h < 1 || w.toLong() * h > 4_000_000) throw No("一次最多取 400 万个像素")
                val name = "px${++given}"; out.give(name, f.pixels(area, w, h)); buildJsonObject { put("width", w); put("height", h); put("data", name) } }
            "hold" -> { val p = points(o["at"]); step("screen.hold", buildJsonObject { put("at", p.joinToString(";") { "${it.x},${it.y}" }) }); buildJsonObject { put("hand", hand); put("timestamp", moment(System.nanoTime())) } }
            "taps" -> { val p = points(o["at"]); val n = o.int("times", 1); val ms = o.int("ms", 50); val gap = o.int("gap", 80)
                if (n !in 1..10 || n * p.size > 10) throw No("一次最多点 10 下，几根手指一起点时合起来算"); if (ms !in 8..1500 || gap !in 20..1500 || n * (ms + gap) > 6000) throw No("每下的毫秒数写 8 到 1500，间隔写 20 到 1500，加起来不超过 6 秒")
                step("screen.hold", buildJsonObject { put("at", p.joinToString(";") { "${it.x},${it.y}" }); put("times", n); put("ms", ms); put("gap", gap) }); JsonNull }
            "go" -> { val h = finger(o); val ms = o.int("ms", 30); if (ms !in Strokes.MIN..LONGEST) throw No("移动的毫秒数写 ${Strokes.MIN} 到 $LONGEST")
                val to = (o["to"] as? JsonArray).orEmpty().map { points(it) }; if (to.isEmpty() || to.size > 500) throw No("要移到哪里？路线写 1 到 500 个位置")
                val n = h.slots.size; if (to.any { it.size != n }) throw No("按下了 $n 根手指，移动时也要写 $n 个位置"); moving(h) { h.go(to, ms) } }
            "stay" -> { val h = finger(o); val ms = o.int("ms", 500); if (ms !in Strokes.MIN..60_000) throw No("停留的毫秒数写 ${Strokes.MIN} 到 60000"); moving(h) { h.stay(ms) } }
            "cut" -> if (o["hand"] != null) moving(finger(o)) { finger(o).cancel() } else about(keep(shot().cut(area ?: throw No("cut 要写剪哪一块：[左, 上, 右, 下]"))))
            "nudge" -> { val h = finger(o); if (h.slots.size != 1) throw No("moveBy 只能用一根手指"); val ms = o.int("ms", 30); if (ms !in Strokes.MIN..2_000) throw No("moveBy 的毫秒数写 ${Strokes.MIN} 到 2000")
                val (dx, dy) = listOf("dx", "dy").map { k -> (o[k] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() && it in -20_000.0..20_000.0 }?.let { Math.round(it).toInt() } ?: throw No("moveBy 写成 moveBy(横着挪多少, 竖着挪多少, 毫秒)") }
                val (w, z) = FdsAccessibilityService.instance?.let { LiveScreen.size(it) } ?: throw No("无障碍服务没有打开")
                spot(System.nanoTime()) { h.moveBy(dx, dy, ms) { p -> Strokes.P(p.x.coerceIn(0, w - 1), p.y.coerceIn(0, z - 1)) } } }
            "observe" -> { val a = area; val n = next.incrementAndGet(); touch("observe"); watchers[n] = Watcher(a); JsonPrimitive(n) }
            "unobserve" -> { watchers.remove(o.int("watch")); rest(); JsonNull }
            "together" -> { if (app.fds.tools.screen.TouchShield.enabled(out.context ?: throw No("这里不能用"))) throw No("「屏蔽人手触摸」开着，不能一起操作。先在 AI 权限里关掉它"); letGo("换成和用户一起操作")
                together = true; try { touch("together") } catch (e: Exception) { together = false; rest(); throw e }
                // 手还按着就先不等，等他离开时自己开始；系统不让接的要当场说
                val end = System.nanoTime() + 1_500_000_000L; while (!app.fds.launcher.TouchLink.joined && app.fds.launcher.TouchLink.why.isEmpty() && app.fds.launcher.TouchLink.open && System.nanoTime() < end) Thread.sleep(10)
                app.fds.launcher.TouchLink.why.takeIf { it.isNotEmpty() }?.let { together = false; rest(); throw No(it) }; JsonNull }
            // 只说这台手机能不能用、为什么，不看手指在哪，所以和 size 一样不用权限
            "touchable" -> { val t = app.fds.launcher.TouchLink.can(); val shield = out.context?.let { app.fds.tools.screen.TouchShield.enabled(it) } == true
                buildJsonObject { put("protocol", t.protocol); put("device", t.device); put("maxFingers", t.most); put("tracking", if (t.protocol.isEmpty()) "" else if (t.byId) "id" else "position")
                    put("observe", t.observe); put("concurrent", t.concurrent && !shield); put("reason", t.why.ifEmpty { if (shield) "「屏蔽人手触摸」开着，不能一起操作。先在 AI 权限里关掉它" else "" }) } }
            "apart" -> { together = false; letGo("不再一起操作"); rest(); JsonNull }
            "now" -> JsonPrimitive(moment(System.nanoTime()))
            // 只是屏幕有多大，不看画面，所以不用任何权限
            "size" -> LiveScreen.size(out.context ?: throw No("这里不能用")).let { (w, h) -> buildJsonObject { put("width", w); put("height", h) } }
            "glide" -> { val h = finger(o); if (h.slots.size != 1) throw No("glide 只能用一根手指。几根手指一起走用 move 或 path")
                val l = (o["to"] as? JsonArray).orEmpty(); val times = l.map { p -> ((p as? JsonArray)?.takeIf { it.size == 3 }?.get(2) as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }?.let { Math.round(it).toInt() } ?: throw No("路线的每个位置写成 [横, 竖, 毫秒]") }
                if (l.size !in 1..20 || times.first() < 1 || times.zipWithNext().any { (a, b) -> b <= a } || times.last() > 2_000) throw No("路线写 1 到 20 个位置，毫秒从这次调用算起，越往后越大，最长 2000")
                val to = l.map { p -> points(JsonArray(listOf(JsonArray((p as JsonArray).take(2)))))[0] }
                spot(System.nanoTime()) { h.glide(to, times) } }
            "cost" -> { val h = finger(o); buildJsonObject { h.cost().forEach { (k, v) -> put(k, Math.round(v * 10) / 10.0) } } }
            "up" -> { fingers[o.int("hand")]?.release(); JsonNull }
            "load" -> about(files.mine(o.text("path"))?.let { keep(readPicture(it)) } ?: step("fs.picture_read", buildJsonObject { put("path", real(o.text("path"))) }).int("picture"))
            "save" -> { val k = if (picture(id) != null) id else keep(shot()); step("fs.picture_write", buildJsonObject { put("path", real(o.text("path"))); put("picture", k.toString()) }); JsonNull }
            "mark" -> { val f = shot(); val names = (o["names"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim().orEmpty() }.orEmpty(); if (names.size > VisionSet.KINDS || names.any { it.length !in 1..40 } || names.toSet().size != names.size) throw No("名字写成 [\"猫\", \"狗\"]，每个 1 到 40 个字，不能重复")
                val start = (o["boxes"] as? JsonArray).orEmpty().take(Marks.MAX).mapIndexed { i, x -> val who = "第 ${i + 1} 个框"; val b = x as? JsonObject ?: throw No("$who 要写成 { box, name }"); val v = VisionTracks.box(b, who).map { it.toFloat() }; val n = b.text("name")
                    val k = if (n.isNotEmpty()) names.indexOf(n).takeIf { it >= 0 } ?: throw No("$who 的 name「$n」不在名字里") else b.int("classId", 0).takeIf { it in 0..maxOf(0, names.size - 1) } ?: throw No("$who 的 classId 不对")
                    Marks.Box(((v[0] - f.ox) / f.scale).coerceIn(0f, f.w.toFloat()), ((v[1] - f.oy) / f.scale).coerceIn(0f, f.h.toFloat()), ((v[2] - f.ox) / f.scale).coerceIn(0f, f.w.toFloat()), ((v[3] - f.oy) / f.scale).coerceIn(0f, f.h.toFloat()), k) }
                val got = out.mark(f, names, start); if (got == null) JsonNull else buildJsonArray { for (b in got) { val v = listOf(f.ox + b.l * f.scale, f.oy + b.t * f.scale, f.ox + b.r * f.scale, f.oy + b.b * f.scale).map { Math.round(it) }
                    add(buildJsonObject { put("x", (v[0] + v[2]) / 2); put("y", (v[1] + v[3]) / 2); put("box", JsonArray(v.map { JsonPrimitive(it) })); names.getOrNull(b.kind)?.let { put("name", it); put("classId", b.kind) } }) } } }
            "drop" -> { synchronized(pictures) { pictures.remove(id)?.let { kept -= it.px.size } }; JsonNull }
            "model" -> { if (models.size >= MODELS) throw No("最多同时开 $MODELS 个模型。用完的先 await m.close()，加载写在循环外面"); val m = out.models(); val own = files.mine(o.text("path"))
                if (own != null) handOver(android.os.ParcelFileDescriptor.open(own, android.os.ParcelFileDescriptor.MODE_READ_ONLY), own.length()) else step("model.open", buildJsonObject { put("path", real(o.text("path"))) }); val (f, size) = file ?: throw No("模型文件没有打开"); file = null
                val got = f.use { m.open(it, size, o.text("use"), o.int("threads", 0)) }; models[got.id] = got
                buildJsonObject { put("id", got.id); put("inputs", specs(got.inputs)); put("outputs", specs(got.outputs)) } }
            "run" -> { val m = models[o.int("model")] ?: throw No("模型已经关闭")
                buildJsonArray { for (t in out.models().run(m, (o["inputs"] as? JsonArray).orEmpty().map { tensor(m, it as JsonObject) })) { val name = "px${++given}"; out.give(name, t.data)
                    add(buildJsonObject { put("name", t.name); put("type", t.type); put("shape", shape(t.shape)); put("data", name) }) } } }
            "forget" -> { models.remove(o.int("model"))?.let { out.models().drop(it) }; JsonNull }
            else -> throw No("不认识的请求：$op")
        }
    }

    // ---- 按在屏幕上的手指 ----

    /** 按下过的，各有各的编号。松开的留一会儿，好说清为什么松开了。 */
    private val fingers = java.util.concurrent.ConcurrentHashMap<Int, HeldFingers>(); private var hand = 0; private var count = 0
    private fun letGo(why: String) = fingers.values.forEach { it.release(why) }
    @Volatile private var decided = 0L; @Volatile private var decidedAt = -1L
    private fun finger(o: JsonObject) = fingers[o.int("hand")] ?: throw No("手指已经松开")
    /** 走完或者中途停下，告诉插件手指最后在哪。 */
    private fun moving(h: HeldFingers, act: () -> Unit): JsonElement { try { act() } catch (e: HeldFingers.Lost) { throw No(e.message.orEmpty()) }
        return buildJsonObject { put("at", buildJsonArray { h.where().forEach { p -> add(buildJsonArray { add(JsonPrimitive(p.x)); add(JsonPrimitive(p.y)) }) } }); put("timestamp", moment(System.nanoTime())) } }
    private fun spot(at: Long, act: () -> Strokes.P): JsonElement = try { act().let { buildJsonObject { put("x", it.x); put("y", it.y); put("timestamp", moment(at)) } } } catch (e: HeldFingers.Lost) { throw No(e.message.orEmpty()) }
    /** 从插件开始运行算起的毫秒数，画面、手指、动作都用这一个钟。 */
    private fun moment(at: Long) = Math.round((at - born) / 1e5) / 10.0

    // ---- 用户的手 ----

    private class Watcher(val area: Frame.Area?) { val on = HashSet<Int>() }
    private val watchers = java.util.concurrent.ConcurrentHashMap<Int, Watcher>()
    @Volatile private var together = false
    @Volatile private var touchApps: Set<String> = emptySet()
    /** 现在前面的应用里，能不能知道用户的手在哪、能不能一起操作。 */
    @Volatile private var touching = false
    private var toucher: Thread? = null

    /** 用户同意过的应用，只在这次运行里有效。只由 [TouchTool] 调用。 */
    fun allowTouch(apps: Set<String>) { touchApps = touchApps + apps }

    private fun touch(mode: String) {
        val c = out.context ?: throw No("这里不能用"); step("screen.touch", buildJsonObject { put("mode", mode) })
        app.fds.launcher.TouchLink.start(c, this); app.fds.launcher.TouchLink.onHand = ::felt
        if (toucher?.isAlive == true) return
        toucher = Thread({ try { while (!out.stopped && app.fds.launcher.TouchLink.open) {
            val ok = try { out.within { mayTouch() } } catch (e: InterruptedException) { throw e } catch (_: Exception) { false }
            if (!ok && together && touching) letGo("前面的应用换了，或者弹出了别的窗口")
            touching = ok; val want = ok && together; if (want != app.fds.launcher.TouchLink.wanted) app.fds.launcher.TouchLink.join(want)
            Thread.sleep(50)
        } } catch (_: InterruptedException) { }; touching = false }, "fds-touch-guard").apply { isDaemon = true; start() }
        val end = System.nanoTime() + 1_000_000_000L; while (!(touching && (!together || app.fds.launcher.TouchLink.wanted)) && System.nanoTime() < end) Thread.sleep(10)
    }
    /** 打字、锁屏、FDS 的页面、受保护的应用：手按在哪里一概不告诉，也不接过来。 */
    private fun mayTouch(): Boolean {
        if (SelfGuard.active()) return false
        val s = FdsAccessibilityService.instance ?: return false; val pkg = s.rootInActiveWindow?.packageName?.toString() ?: return false
        if (pkg == s.packageName || ScreenPrivacy.isMoneyApp(pkg) || ScreenPrivacy.isProtected(pkg)) return false
        if (s.windows.any { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD } || s.getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked) return false
        val v = out.verdict("screen.touch"); return v.verdict == CageGate.Verdict.DIRECT || v.verdict == CageGate.Verdict.ASK && v.apps.isNotEmpty() && touchApps.containsAll(v.apps)
    }
    /** 落点上最上面的窗口得是应用自己的，不能是盖在上面的别的窗口。 */
    private fun onApp(x: Int, y: Int): Boolean { val s = FdsAccessibilityService.instance ?: return false; val front = s.rootInActiveWindow?.packageName?.toString(); val r = android.graphics.Rect()
        val w = s.windows.filter { it.getBoundsInScreen(r); r.contains(x, y) }.maxByOrNull { it.layer } ?: return false
        return w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && w.root?.packageName?.toString() == front }
    private fun felt(h: app.fds.launcher.TouchLink.Hand) {
        if (h.kind == 2 || watchers.isEmpty()) return
        val near = watchers.filterValues { w -> if (h.kind == 0) w.area.let { it == null || h.x in it.left until it.right && h.y in it.top until it.bottom } else h.id in w.on }; if (near.isEmpty()) return
        if (h.kind == 0 && !(touching && try { onApp(h.x, h.y) } catch (_: Exception) { false })) return
        for ((n, w) in near) { if (h.kind == 0) w.on.add(h.id) else w.on.remove(h.id)
            out.hand(buildJsonObject { put("watch", n); put("kind", if (h.kind == 0) "down" else "up"); put("id", h.id); put("x", h.x); put("y", h.y); put("timestamp", moment(h.at)) }.toString()) }
    }
    /** 没人用了就断开。 */
    private fun rest() { if (watchers.isEmpty() && !together) quit() }
    private fun quit() { together = false; watchers.clear(); toucher?.interrupt(); toucher = null; app.fds.launcher.TouchLink.quit(this) }

    /** 用户同意了按住：真的按下去，并记住同意的是哪些应用。只由 [HoldTool] 调用。 */
    fun holding(s: FdsAccessibilityService, at: List<Strokes.P>, scope: CageRuntime.Scope?, apps: Set<String>) {
        decided = 0; val h = HeldFingers.press(s, at, scope) { still(apps, it) }; if (fingers.size > 40) fingers.entries.removeAll { it.value.over != null }
        // 最后一位是占的位置：同时按着的几组不会一样，脚本那边靠它分开排队
        hand = ++count * 10 + h.slots[0]; fingers[hand] = h
        // 按下的那一瞬间插件被停掉了
        if (out.stopped) h.release("插件已经停止")
    }
    /** 每次移动都按这个插件现在的权限再判断；同一个画面 100 毫秒内不重复算。返回空 = 可以。 */
    private fun still(apps: Set<String>, again: Boolean): String? {
        if (out.stopped) return "插件已经停止"
        val g = BridgeForeground.generation(); val t = System.nanoTime(); if (!again && g == decidedAt && t - decided < 100_000_000L) return null
        val v = out.verdict("screen.hold")
        if (v.verdict == CageGate.Verdict.DENY) return v.reason
        if (v.verdict == CageGate.Verdict.ASK && !apps.containsAll(v.apps)) return "前面的应用换了"
        decidedAt = g; decided = t; return null
    }
    /** 一个点，或者几根手指各一个点：[[x, y], …]。 */
    private fun points(a: JsonElement?): List<Strokes.P> {
        val l = (a as? JsonArray)?.map { p -> val v = (p as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull }; if (v == null || v.size != 2 || v.any { it == null || !it.isFinite() }) throw No("位置要写成两个数：横、竖"); Strokes.P(Math.round(v[0]!!).toInt(), Math.round(v[1]!!).toInt()) }.orEmpty()
        if (l.isEmpty() || l.size > HeldFingers.MAX) throw No("手指写 1 到 ${HeldFingers.MAX} 根")
        FdsAccessibilityService.instance?.let { s -> val (w, h) = LiveScreen.size(s); l.firstOrNull { it.x !in 0 until w || it.y !in 0 until h }?.let { throw No("位置（${it.x}，${it.y}）在屏幕外面，屏幕是 $w × $h") } }
        return l
    }

    private fun shape(s: LongArray) = JsonArray(s.map { JsonPrimitive(it) })
    private fun specs(l: List<Spec>) = buildJsonArray { for (s in l) add(buildJsonObject { put("name", s.name); put("type", s.type); put("shape", shape(s.shape)) }) }
    /** 一个输入：picture 是画面或图片的编号，由这边缩放换算；data 是代码里自己准备的数字。 */
    private fun tensor(m: ModelRunner.Model, o: JsonObject): TensorIn {
        val s = m.inputs.firstOrNull { it.name == o.text("name") } ?: throw No("模型没有叫「${o.text("name")}」的输入。它有：" + m.inputs.joinToString("、") { it.name })
        fun list(k: String) = (o[k] as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull?.toFloat() ?: throw No("$k 要写成数字的清单") }?.toFloatArray() ?: FloatArray(0)
        if (o["data"] != null) return Tensors.numbers(s, java.util.Base64.getDecoder().decode(o.text("data")), (o["shape"] as? JsonArray).orEmpty().map { (it as JsonPrimitive).doubleOrNull?.toLong() ?: 0L }.toLongArray())
        val f = o.int("picture").let { frames[it] ?: picture(it) } ?: throw No("这一帧太旧，已经丢掉了。先用 cut 剪下来，或者拿到画面就马上用")
        val r = list("range"); if (r.size != 0 && r.size != 2) throw No("range 写成 [0, 1] 这样两个数"); val std = list("std"); if (std.any { it == 0f }) throw No("std 不能是 0")
        return Tensors.picture(f, s, Tensors.Look(area(o["area"]), o.int("width", 0), o.int("height", 0), o.text("order").equals("bgr", true), r.getOrElse(0) { 0f }, r.getOrElse(1) { 1f }, list("mean"), std))
    }

    private fun step(tool: String, args: JsonObject): JsonObject { val (ok, t) = out.step(tool, args); if (!ok) throw No(t); return kotlinx.serialization.json.Json.parseToJsonElement(t) as JsonObject }
    private fun about(id: Int) = picture(id)!!.let { f -> buildJsonObject { put("id", id); put("width", f.width); put("height", f.height) } }
    private fun hits(l: List<Frame.Hit>, score: Boolean) = buildJsonArray { for (h in l) add(buildJsonObject { put("x", h.x); put("y", h.y); put("left", h.left); put("top", h.top); put("right", h.right); put("bottom", h.bottom); if (score) put("like", Math.round(h.score * 1000) / 1000.0) else put("size", h.size) }) }

    // ---- 一帧一帧地给 ----

    internal sealed class Look { object Clear : Look(); class Wait(val why: String) : Look(); class Ask(val apps: Set<String>) : Look(); class No(val why: String) : Look() }
    private class Seen(val change: Long, val look: Look, val front: String, val since: Long, val ox: Int, val oy: Int, val w: Int, val h: Int, val epoch: Int)
    @Volatile private var seen: Seen? = null
    private var guard: Thread? = null
    /** 刚判断过的那个应用，只在盯着的线程里用。 */
    private var front = ""
    private var last = 0L; private var lastId = 0; private var told = ""; private val refused = HashSet<Set<String>>()

    /** 单独一条线程盯着前面是什么应用，取画面时不用等。换了窗口马上重新判断，没换也定时再看。 */
    private fun look() {
        guard?.interrupt(); seen = null
        guard = Thread({ try {
            while (!out.stopped && !Thread.interrupted()) {
                val change = BridgeForeground.generation(); val s = live ?: return@Thread; if (s.over) return@Thread
                val w = s.width; val h = s.height; val old = seen; val l = try { out.within { judge() } } catch (e: InterruptedException) { throw e } catch (_: Exception) { Look.Wait("看不清前面是什么应用") }
                // 只交判断「可以看」之后才出现的画面；刚换过来时，切换动画里还有上一个应用，等它放完
                // 还是同一个应用，中间最多只有它自己开了个新窗口，就不用等
                val same = old != null && old.look === Look.Clear && l === Look.Clear && old.front == front && change - old.change <= 1
                val at = if (same) old!!.since else System.nanoTime() + SETTLE * 1_000_000
                val (ox, oy) = if (l === Look.Clear) corner(s) else 0 to 0
                if (change == BridgeForeground.generation()) {
                    val still = same && old!!.w == w && old.h == h && old.ox == ox && old.oy == oy
                    seen = Seen(change, l, front, at, ox, oy, w, h, if (still) old!!.epoch else epochs.incrementAndGet()); if (l === Look.Clear && !same) s.again(SETTLE + 10) }
                var n = 0; while (n++ < 25 && BridgeForeground.generation() == change && s.width == w && s.height == h && !out.stopped) Thread.sleep(10)
            }
        } catch (_: InterruptedException) { } }, "fds-live-guard").apply { isDaemon = true; start() }
    }

    private fun judge(): Look {
        if (SelfGuard.active()) return Look.Wait("前面是 FDS 的页面，切到要看的应用就会继续")
        val s = FdsAccessibilityService.instance ?: return Look.No("无障碍服务没有打开，认不出前面是什么应用。在 FDS 的权限页打开它")
        front = s.rootInActiveWindow?.packageName?.toString() ?: return Look.Wait("看不清前面是什么应用")
        if (front == s.packageName) return Look.Wait("前面是 FDS 的页面，切到要看的应用就会继续")
        if (PairingScreenGuard.captureWindow(s) == null || ScreenPrivacy.isMoneyApp(front)) return Look.Wait("前面的页面受保护，或者正在切换")
        if (!NotificationFrame.screenClear(s)) return Look.Wait("画面上有通知或系统界面，收起来就会继续")
        val v = out.verdict("screen.watch")
        return when (v.verdict) {
            CageGate.Verdict.DENY -> Look.No(v.reason)
            CageGate.Verdict.DIRECT -> Look.Clear
            // 桌面这类不属于某个应用的画面，没有可以同意的对象，等切到应用再说
            CageGate.Verdict.ASK -> if (v.apps.isEmpty()) Look.Wait("还没有切到要看的应用") else if (allowed.containsAll(v.apps)) Look.Clear else Look.Ask(v.apps)
        }
    }

    /** 只共享一个小窗口时，画面的左上角在屏幕的哪里。 */
    private fun corner(s: LiveScreen): Pair<Int, Int> {
        val a = FdsAccessibilityService.instance ?: return 0 to 0; val (w, h) = LiveScreen.size(a); if (s.width == w && s.height == h) return 0 to 0
        val r = android.graphics.Rect(); a.rootInActiveWindow?.getBoundsInScreen(r); return if (r.width() == s.width && r.height() == s.height) r.left to r.top else 0 to 0
    }

    private fun frame(): JsonElement {
        val s = live ?: throw No("还没有开始看屏幕，先写 const cam = await watch()"); var idle = 0L
        while (true) {
            if (out.stopped) throw No("已停止")
            if (s.over) throw No("屏幕共享已经结束")
            val v = seen; if (v == null || v.change != BridgeForeground.generation()) { Thread.sleep(3); continue }
            when (val l = v.look) {
                is Look.No -> throw No(l.why)
                is Look.Wait -> { if (told != l.why) { told = l.why; out.say("（等着：${l.why}）") }; idle = 0; Thread.sleep(30) }
                is Look.Ask -> {
                    if (l.apps in refused) throw No("你没有同意看这个应用")
                    val (ok, why) = out.step("screen.watch", JsonObject(emptyMap()))
                    if (!ok) { if (out.verdict("screen.watch").apps == l.apps) refused.add(l.apps); throw No(why) }
                    told = ""; seen = null; look()
                }
                Look.Clear -> {
                    told = ""; val from = System.nanoTime()
                    val got = s.grab(max(last, v.since), 100, v.ox, v.oy)
                    // 取画面的这一会儿又换了窗口：这一帧不算
                    if (BridgeForeground.generation() != v.change) continue
                    // 刚转屏，还没重新判断：等一下再取，免得位置和大小对不上
                    if (got != null && (v.w != s.width || v.h != s.height)) { Thread.sleep(3); continue }
                    if (got != null) { last = got.first; lastId = next.incrementAndGet(); stamps[lastId] = v.epoch to got.first; frames[lastId] = got.second; return shown(lastId, got.first, false) }
                    idle += System.nanoTime() - from
                    // 画面一直没动：把同一帧再给一次，免得插件卡在这里
                    if (idle > STILL && last >= v.since) frames[lastId]?.let { return shown(lastId, last, true) }
                }
            }
        }
    }
    private fun shown(id: Int, at: Long, still: Boolean) = frames.getValue(id).let { f -> buildJsonObject {
        put("id", id); put("width", f.width); put("height", f.height); put("time", (at - born) / 1_000_000); put("timestamp", moment(at)); put("age", (System.nanoTime() - at) / 1_000_000); put("still", still)
        put("bounds", VisionSession.box(VisionSession.bounds(f))); put("epoch", stamps[id]?.first ?: 0) } }

    companion object {
        /** 正在运行的插件，各有各的，按身份找。 */
        private val all = java.util.concurrent.ConcurrentHashMap<String, LiveDesk>()
        fun of(subject: String?): LiveDesk? = subject?.let(all::get)
        fun put(d: LiveDesk) { all[d.subject] = d }
        fun remove(d: LiveDesk) { all.remove(d.subject, d) }
        private const val LONGEST = 10_000
        private const val FRAMES = 4; private const val PICTURES = 500; private const val MODELS = 4; private const val PIXELS = 20_000_000L; private const val STILL = 1_000_000_000L
        /** 切换应用的动画时间，毫秒。 */
        private const val SETTLE = 400L

        private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
        private fun JsonObject.int(k: String, default: Int = -1): Int = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.let { (it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull())?.toInt() } ?: default
        internal fun hex(c: Int) = "#" + String.format(java.util.Locale.US, "%06x", c)
        internal fun colour(t: String): Int { val s = t.trim().removePrefix("#"); val l = if (s.length == 3) s.map { "$it$it" }.joinToString("") else s
            return l.takeIf { it.length == 6 }?.toIntOrNull(16)?.takeIf { it >= 0 } ?: throw IllegalArgumentException("颜色写成 \"#ff3b30\" 这样") }
        internal fun area(a: JsonElement?): Frame.Area? { if (a == null || a is JsonNull) return null
            val v = (a as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull?.toInt() }; if (v == null || v.size != 4 || v.any { it == null }) throw IllegalArgumentException("区域写成 [左, 上, 右, 下] 四个数字")
            val (l, t, r, b) = v.map { it!! }; if (r <= l || b <= t) throw IllegalArgumentException("区域不对：右边要比左边大，下边要比上边大"); return Frame.Area(l, t, r, b) }
        private fun real(p: String) = p.trim().let { if (it == "/sdcard" || it.startsWith("/sdcard/")) "/storage/emulated/0" + it.removePrefix("/sdcard") else it }
    }
}
