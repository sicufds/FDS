package app.fds.plugin.onnx

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SharedMemory
import app.fds.plugin.wire.ModelWire
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import org.json.JSONArray
import org.json.JSONObject

/**
 * 只管算：给它一个模型和一堆数字，它把结果算出来。没有联网、文件、屏幕任何权限。
 * 模型文件是别人给的，读模型的原生代码出了问题，也只影响这个进程，碰不到 FDS。
 */
class ModelService : Service() {
    private val env by lazy { OrtEnvironment.getEnvironment() }
    private val open = HashMap<Int, OrtSession>()
    private var last = 0
    /** 正在算的那一次，停止时用。 */
    @Volatile private var going: OrtSession.RunOptions? = null
    private val one = Any()
    /** 正在练的那一个，同时只有一个。 */
    @Volatile private var training: TinyTrain? = null

    private val door = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in ModelWire.OPEN..ModelWire.TAKE) return super.onTransact(code, data, reply, flags)
            val back = reply ?: return false
            try { when (code) {
                ModelWire.OPEN -> open(data, back)
                ModelWire.RUN -> run(data, back)
                ModelWire.STOP -> { going?.let { try { it.setTerminate(true) } catch (_: Exception) { } }; training?.stop(); back.writeInt(0) }
                ModelWire.CLOSE -> { val id = data.readInt(); synchronized(one) { open.remove(id)?.close() }; back.writeInt(0) }
                ModelWire.TRAIN -> { val f = requireNotNull(ParcelFileDescriptor.CREATOR.createFromParcel(data)); val size = data.readLong(); val o = JSONObject(data.readString()!!); training?.stop(); training = null; training = TinyTrain(this@ModelService, f, size, o); back.writeInt(0) }
                ModelWire.LOOK -> { val t = training ?: error("没有在训练"); back.writeInt(0); back.writeString(t.about()) }
                ModelWire.FINISH -> { training?.finish(); back.writeInt(0) }
                ModelWire.TAKE -> { val raw = (training ?: error("没有在训练")).result(); training = null
                    SharedMemory.create("fds-model-new", raw.size).use { m -> val to = m.mapReadWrite(); try { to.put(raw) } finally { SharedMemory.unmap(to) }; m.setProtect(android.system.OsConstants.PROT_READ); back.writeInt(0); back.writeInt(raw.size); m.writeToParcel(back, 0) } }
            } } catch (e: Throwable) { back.setDataSize(0); back.setDataPosition(0); back.writeInt(1); back.writeString(e.message?.take(1000) ?: e.javaClass.simpleName) }
            return true
        }
    }
    override fun onBind(i: Intent?): IBinder = door
    /** 没人用了就整个退出，模型占的内存一次还干净。 */
    override fun onDestroy() { super.onDestroy(); Process.killProcess(Process.myPid()) }

    private fun open(data: Parcel, back: Parcel) = synchronized(one) {
        val file = requireNotNull(ParcelFileDescriptor.CREATOR.createFromParcel(data)); val size = data.readLong(); val use = data.readString().orEmpty(); val threads = data.readInt()
        val session = file.use { f -> val model = FileInputStream(f.fileDescriptor).channel.map(FileChannel.MapMode.READ_ONLY, 0, size)
            OrtSession.SessionOptions().use { o ->
                val n = if (threads in 1..8) threads else (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
                when (use) {
                    "", "cpu" -> o.setIntraOpNumThreads(n)
                    // 它自己管线程，外面那层只留一个，免得互相抢
                    "xnnpack" -> { o.setIntraOpNumThreads(1); o.addConfigEntry("session.intra_op.allow_spinning", "0"); o.addXnnpack(mapOf("intra_op_num_threads" to n.toString())) }
                    "nnapi" -> { o.setIntraOpNumThreads(n); o.addNnapi() }
                    else -> error("use 只能写 cpu、xnnpack 或 nnapi")
                }
                env.createSession(model, o)
            } }
        val about = try { JSONObject().put("inputs", list(session.inputInfo)).put("outputs", list(session.outputInfo)).toString() } catch (e: Throwable) { session.close(); throw e }
        last++; open[last] = session
        back.writeInt(0); back.writeInt(last); back.writeString(about)
    }

    private fun list(m: Map<String, ai.onnxruntime.NodeInfo>) = JSONArray().also { l -> for ((name, node) in m) { val t = node.info as? TensorInfo
        l.put(JSONObject().put("name", name).put("type", t?.let { name(it.type) } ?: "other").put("shape", JSONArray(t?.shape?.toList() ?: emptyList<Long>()))) } }

    private fun name(t: OnnxJavaType) = when (t) { OnnxJavaType.FLOAT -> "float32"; OnnxJavaType.FLOAT16 -> "float16"; OnnxJavaType.DOUBLE -> "float64"; OnnxJavaType.INT64 -> "int64"; OnnxJavaType.INT32 -> "int32"
        OnnxJavaType.INT8 -> "int8"; OnnxJavaType.UINT8 -> "uint8"; OnnxJavaType.BOOL -> "bool"; else -> t.name.lowercase() }

    private fun tensor(b: ByteBuffer, type: String, shape: LongArray): OnnxTensor = when (type) {
        "float32" -> OnnxTensor.createTensor(env, b.asFloatBuffer(), shape); "float64" -> OnnxTensor.createTensor(env, b.asDoubleBuffer(), shape)
        "float16" -> OnnxTensor.createTensor(env, b.asShortBuffer(), shape, OnnxJavaType.FLOAT16); "int64" -> OnnxTensor.createTensor(env, b.asLongBuffer(), shape)
        "int32" -> OnnxTensor.createTensor(env, b.asIntBuffer(), shape); "int8" -> OnnxTensor.createTensor(env, b, shape, OnnxJavaType.INT8)
        "uint8" -> OnnxTensor.createTensor(env, b, shape, OnnxJavaType.UINT8); "bool" -> OnnxTensor.createTensor(env, b, shape, OnnxJavaType.BOOL)
        else -> error("不支持的数字类型：$type") }

    private fun run(data: Parcel, back: Parcel) = synchronized(one) {
        val session = open[data.readInt()] ?: error("模型已经关闭"); val n = data.readInt(); require(n in 1..64)
        class In(val name: String, val type: String, val shape: LongArray, val at: Int, val size: Int)
        val ins = List(n) { In(data.readString()!!, data.readString()!!, data.createLongArray()!!, data.readInt(), data.readInt()) }
        val memory = requireNotNull(SharedMemory.CREATOR.createFromParcel(data)); val given = HashMap<String, OnnxTensor>()
        memory.use { m -> val whole = m.mapReadOnly()
            try {
                for (i in ins) { val b = whole.duplicate(); b.position(i.at); b.limit(i.at + i.size); given[i.name] = tensor(b.slice().order(ByteOrder.nativeOrder()), i.type, i.shape) }
                OrtSession.RunOptions().use { o -> going = o
                    try { session.run(given, o).use { answer(it, back) } } finally { going = null } }
            } finally { given.values.forEach { it.close() }; SharedMemory.unmap(whole) } }
    }

    private fun answer(r: OrtSession.Result, back: Parcel) {
        val about = JSONArray(); val parts = ArrayList<ByteBuffer>(); var at = 0L
        for ((name, value) in r) {
            val t = value as? OnnxTensor ?: error("输出「$name」不是数字，暂不支持"); val info = t.info; var type = name(info.type)
            // 半精度的在这里就换成普通小数，代码里不用再处理
            val b = if (type == "float16") { type = "float32"; val f = t.floatBuffer; ByteBuffer.allocateDirect(f.remaining() * 4).order(ByteOrder.nativeOrder()).also { it.asFloatBuffer().put(f) } } else { require(type in ModelWire.WIDTH) { "输出「$name」的类型 $type 暂不支持" }; t.byteBuffer }
            val size = b.remaining(); about.put(JSONObject().put("name", name).put("type", type).put("shape", JSONArray(info.shape.toList())).put("at", at).put("size", size))
            parts.add(b); at += (size + 7L) / 8 * 8; require(at <= ModelWire.MAX_BYTES) { "输出太大" }
        }
        SharedMemory.create("fds-model-out", maxOf(1L, at).toInt()).use { m ->
            val to = m.mapReadWrite(); var p = 0
            try { for (b in parts) { to.position(p); val size = b.remaining(); to.put(b); p += (size + 7) / 8 * 8 } } finally { SharedMemory.unmap(to) }
            m.setProtect(android.system.OsConstants.PROT_READ)
            back.writeInt(0); back.writeString(about.toString()); m.writeToParcel(back, 0)
        }
    }
}
