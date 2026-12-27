package app.fds.plugin.onnx

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.os.PowerManager
import app.fds.plugin.wire.ModelWire
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import org.json.JSONObject

/**
 * 在手机上练一个很小的目标检测模型。图和框从 FDS 递过来的一个文件里读（格式见 [ModelWire]），练好的模型留在内存里等 FDS 来取。
 * 单独一条线程，不挡着模型运行。太热时少用几个核，再热就停下来等凉。
 */
internal class TinyTrain(private val c: Context, file: android.os.ParcelFileDescriptor, size: Long, o: JSONObject) {
    private val width = o.getInt("width"); private val height = o.getInt("height"); private val classes = o.getInt("classes"); private val steps = o.getInt("steps").coerceIn(1, 50_000)
    private val cores = Runtime.getRuntime().availableProcessors(); private val threads = o.optInt("threads", 0).takeIf { it in 1..8 } ?: (cores / 2).coerceIn(1, 4)
    private val dice = java.util.Random(o.optLong("seed", 1))
    private class Shot(val at: Int, val size: Int, val boxes: FloatArray)
    private val data: ByteBuffer = file.use { FileInputStream(it.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, 0, size) }
    private val shots: List<Shot>

    @Volatile private var quit = false
    @Volatile private var enough = false
    @Volatile private var state = "run"; @Volatile private var why = ""; @Volatile private var hot = false
    @Volatile private var done = 0; @Volatile private var loss = 0f; @Volatile private var model: ByteArray? = null
    private val began = System.currentTimeMillis()

    init {
        require(width in 64..1024 && height in 64..1024 && width % 64 == 0 && height % 32 == 0 && classes in 1..80) { "训练的大小不对" }
        data.order(ByteOrder.LITTLE_ENDIAN); require(data.remaining() > 8 && data.int == ModelWire.PACK) { "训练用的数据不对" }; val n = data.int; require(n in 1..100_000) { "训练用的数据不对" }
        shots = List(n) { val s = data.int; require(s in 1..data.remaining()) { "训练用的数据不完整" }; val at = data.position(); data.position(at + s); val m = data.int; require(m in 0..1000 && m * 20 <= data.remaining()) { "训练用的数据不完整" }
            Shot(at, s, FloatArray(m * 5) { data.float }.also { b -> for (i in b.indices step 5) require(b[i] >= 0 && b[i] < classes) { "训练用的数据不对" } }) }
        Thread({ try { go(); if (state == "run") state = "done" } catch (e: Throwable) { why = if (e is OutOfMemoryError) "内存不够。把 size 改小一点再试" else e.message?.take(300) ?: e.javaClass.simpleName; state = "fail" } }, "fds-tiny-train").start()
    }

    fun stop() { quit = true }
    /** 现在就收尾，用练到这一步的。 */
    fun finish() { enough = true }
    fun about(): String = JSONObject().put("state", state).put("why", why).put("step", done).put("steps", steps).put("loss", if (loss.isFinite()) loss.toDouble() else 0.0).put("seconds", (System.currentTimeMillis() - began) / 1000).put("hot", hot).put("size", model?.size ?: 0).toString()
    fun result(): ByteArray = model ?: error("还没有练好")

    private class Batch(val counts: IntArray, val boxes: FloatArray)

    private fun go() {
        val p = open(width, height, classes, dice.nextInt()); check(p != 0L) { "内存不够。把 size 改小一点再试" }; val one = width * height * 3
        // 两块轮着用：这一批在练的时候，下一批已经在准备
        val room = List(2) { ByteBuffer.allocateDirect(one * BATCH).order(ByteOrder.nativeOrder()) }; val loader = Executors.newSingleThreadExecutor()
        try {
            val order = ArrayDeque<Int>(); fun load(b: ByteBuffer) = loader.submit(Callable { val pick = List(BATCH) { if (order.isEmpty()) order.addAll(shots.indices.shuffled(dice)); order.removeFirst() }; b.clear(); val all = pick.map { draw(shots[it], b) }; Batch(IntArray(BATCH) { all[it].size / 5 }, all.fold(FloatArray(0)) { x, y -> x + y }) })
            var next = load(room[0]); val heat = c.getSystemService(PowerManager::class.java)
            for (i in 0 until steps) {
                if (quit) return; if (enough && i > 0) break
                var t = heat?.currentThermalStatus ?: 0
                while (t >= PowerManager.THERMAL_STATUS_SEVERE && !quit && !enough) { hot = true; Thread.sleep(3_000); t = heat?.currentThermalStatus ?: 0 }; hot = false
                val now = next.get(); val b = room[i % 2]; next = load(room[(i + 1) % 2])
                // 开头慢慢加快，后面慢慢放缓。提前收尾时不等它降完
                val rate = (2e-3 * min(1.0, (i + 1) / 60.0) * (.5 + .5 * cos(PI * i / steps)) + 2e-5).toFloat()
                val l = step(p, b, now.counts, now.boxes, rate, if (t >= PowerManager.THERMAL_STATUS_MODERATE) max(1, threads / 2) else threads, one); check(l != -1f) { "内存不够。把 size 改小一点再试" }; check(l.isFinite()) { "练着练着算乱了，再运行一次" }
                loss = if (i == 0) l else loss * .95f + l * .05f; done = i + 1
            }
            if (!quit) model = onnx(p)
        } finally { loader.shutdownNow(); loader.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS); close(p) }
    }

    private val sheet = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888); private val px = IntArray(width * height); private val row = ByteArray(width * height * 3); private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    /** 每次都稍微放大缩小、挪一点、亮一点暗一点，免得模型死记硬背。只在准备的那条线程上用。 */
    private fun draw(s: Shot, to: ByteBuffer): FloatArray {
        val raw = ByteArray(s.size); data.duplicate().let { it.position(s.at); it.get(raw) }; val b = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: error("有一张图读不出来")
        fun some(r: Double) = (dice.nextDouble() * 2 - 1) * r
        val k = (min(width.toDouble() / b.width, height.toDouble() / b.height) * exp(some(.15))).toFloat(); val dx = ((width - b.width * k) / 2 + some(.08) * width).toFloat(); val dy = ((height - b.height * k) / 2 + some(.08) * height).toFloat()
        val light = 1 + some(.25); val add = some(15.0).toFloat(); fun tone() = (light * (1 + some(.07))).toFloat()
        paint.colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(tone(), 0f, 0f, 0f, add, 0f, tone(), 0f, 0f, add, 0f, 0f, tone(), 0f, add, 0f, 0f, 0f, 1f, 0f)))
        sheet.eraseColor(GREY); Canvas(sheet).drawBitmap(b, Matrix().apply { setScale(k, k); postTranslate(dx, dy) }, paint); b.recycle(); sheet.getPixels(px, 0, width, 0, 0, width, height)
        var i = 0; for (v in px) { row[i++] = (v shr 16).toByte(); row[i++] = (v shr 8).toByte(); row[i++] = v.toByte() }; to.put(row)
        val out = ArrayList<Float>()
        for (j in s.boxes.indices step 5) { val w = s.boxes[j + 3] * k; val h = s.boxes[j + 4] * k; val x = s.boxes[j + 1] * k + dx; val y = s.boxes[j + 2] * k + dy
            val l = max(0f, x - w / 2); val t = max(0f, y - h / 2); val r = min(width.toFloat(), x + w / 2); val d = min(height.toFloat(), y + h / 2)
            // 挪出去一大半的不算，不然等于教它认半截
            if (r - l > 2 && d - t > 2 && (r - l) * (d - t) > .3f * w * h) { out.add(s.boxes[j]); out.add((l + r) / 2); out.add((t + d) / 2); out.add(r - l); out.add(d - t) } }
        return out.toFloatArray()
    }

    companion object {
        private const val BATCH = 8; private const val GREY = 0xFF727272.toInt()
        init { System.loadLibrary("fds_tiny") }
        @JvmStatic private external fun open(w: Int, h: Int, classes: Int, seed: Int): Long
        @JvmStatic private external fun step(p: Long, images: ByteBuffer, counts: IntArray, boxes: FloatArray, rate: Float, threads: Int, bytes: Int): Float
        @JvmStatic private external fun onnx(p: Long): ByteArray
        @JvmStatic private external fun close(p: Long)
    }
}
