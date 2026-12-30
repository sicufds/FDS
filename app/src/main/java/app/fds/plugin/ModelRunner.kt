package app.fds.plugin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.SharedMemory
import app.fds.OptionalPackage
import app.fds.plugin.wire.ModelWire
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/** 连着「模型运行模块」。模型在那边的进程里算，数字用共享内存来回，不经过文字。都会阻塞，只能在后台线程用。 */
internal class ModelRunner(private val c: Context) {
    class Model(val id: Int, val inputs: List<Spec>, val outputs: List<Spec>)
    private class Gone : IllegalStateException("模型运行意外停止，可能是内存不足或模型文件异常")
    class Out(val name: String, val type: String, val shape: LongArray, val data: ByteArray)

    @Volatile private var door: IBinder? = null
    private var link: ServiceConnection? = null
    /** 送数字用的一块内存，够大就一直用，不用每次重新要。 */
    private var room: SharedMemory? = null; private var view: ByteBuffer? = null

    private fun bind(): IBinder {
        door?.takeIf { it.isBinderAlive }?.let { return it }
        if (!OptionalPackage.MODEL.ready(c)) throw IllegalStateException(MISSING)
        link?.let { try { c.unbindService(it) } catch (_: Exception) { } }
        val got = CountDownLatch(1)
        val l = object : ServiceConnection {
            override fun onServiceConnected(n: ComponentName?, b: IBinder?) { door = b; got.countDown() }
            override fun onServiceDisconnected(n: ComponentName?) { door = null }
            override fun onNullBinding(n: ComponentName?) { got.countDown() }
        }
        link = l
        val ok = try { c.bindService(Intent().setComponent(ComponentName(ModelWire.PACKAGE, ModelWire.SERVICE)), l, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT) } catch (_: SecurityException) { false }
        if (!ok || !got.await(20, TimeUnit.SECONDS)) throw IllegalStateException("「模型运行模块」未启动。卸载它，再到「插件与扩展」里重新下载")
        return door ?: throw IllegalStateException("「模型运行模块」未启动，请再运行一次")
    }

    /** 这个插件自己正在算、正在练。模块是大家共用的，没有在算就不去叫停，免得停掉别的插件的。 */
    private val busy = java.util.concurrent.atomic.AtomicInteger(); @Volatile private var training = false

    private fun <T> call(code: Int, write: (Parcel) -> Unit, read: (Parcel) -> T): T {
        running.add(this); val b = bind(); val data = Parcel.obtain(); val back = Parcel.obtain(); busy.incrementAndGet()
        try {
            write(data)
            try { b.transact(code, data, back, 0) } catch (_: RemoteException) { door = null; throw Gone() }
            if (back.readInt() != 0) throw IllegalStateException("模型出错：" + back.readString())
            return read(back)
        } finally { busy.decrementAndGet(); data.recycle(); back.recycle() }
    }

    fun open(file: ParcelFileDescriptor, size: Long, use: String, threads: Int): Model = try { load(file, size, use, threads) } catch (e: Gone) {
        // 上一次运行刚结束，那边的进程正在退出，碰巧连上了它：等一下再连新的
        Thread.sleep(500); load(file, size, use, threads) }

    private fun load(file: ParcelFileDescriptor, size: Long, use: String, threads: Int): Model = call(ModelWire.OPEN, { d -> file.writeToParcel(d, 0); d.writeLong(size); d.writeString(use); d.writeInt(threads) }) { r ->
        val id = r.readInt(); val o = JSONObject(r.readString()!!); fun list(k: String) = o.getJSONArray(k).let { l -> List(l.length()) { spec(l.getJSONObject(it)) } }
        Model(id, list("inputs"), list("outputs")) }

    @Synchronized fun run(m: Model, ins: List<TensorIn>): List<Out> {
        val at = IntArray(ins.size); var all = 0L
        for ((i, t) in ins.withIndex()) { at[i] = all.toInt(); all += (t.size + 7L) / 8 * 8; require(all <= ModelWire.MAX_BYTES) { "输入过大" } }
        if ((room?.size ?: 0) < all) { free(); room = SharedMemory.create("fds-model-in", maxOf(1L, all).toInt()).also { view = it.mapReadWrite() } }
        val to = view!!
        for ((i, t) in ins.withIndex()) { val b = to.duplicate(); b.position(at[i]); b.limit(at[i] + t.size); t.write(b.slice().order(ByteOrder.nativeOrder())) }
        return call(ModelWire.RUN, { d -> d.writeInt(m.id); d.writeInt(ins.size); for ((i, t) in ins.withIndex()) { d.writeString(t.name); d.writeString(t.type); d.writeLongArray(t.shape); d.writeInt(at[i]); d.writeInt(t.size) }; room!!.writeToParcel(d, 0) }) { r ->
            val about = JSONArray(r.readString()!!)
            SharedMemory.CREATOR.createFromParcel(r).use { memory -> val from = memory.mapReadOnly()
                try { List(about.length()) { val o = about.getJSONObject(it); val s = spec(o); val b = from.duplicate(); b.position(o.getInt("at")); Out(s.name, s.type, s.shape, ByteArray(o.getInt("size")).also { x -> b.get(x) }) } } finally { SharedMemory.unmap(from) } }
        }
    }
    private fun spec(o: JSONObject) = Spec(o.getString("name"), o.getString("type"), o.getJSONArray("shape").let { l -> LongArray(l.length()) { l.getLong(it) } })
    private fun free() { view?.let { SharedMemory.unmap(it) }; view = null; room?.close(); room = null }

    // ---- 训练：在模块里自己的线程上练，这边隔一会儿问一次 ----

    val gym = object : VisionTrain.Gym {
        override fun start(data: java.io.File, options: String) {
            if (!OptionalPackage.MODEL.fresh(c)) throw IllegalStateException(OLD)
            if (!gymUser.compareAndSet(null, this@ModelRunner) && gymUser.get() !== this@ModelRunner) throw IllegalStateException("另一个插件正在训练，等它练完再试")
            training = true
            ParcelFileDescriptor.open(data, ParcelFileDescriptor.MODE_READ_ONLY).use { f -> call(ModelWire.TRAIN, { d -> f.writeToParcel(d, 0); d.writeLong(data.length()); d.writeString(options) }) { } } }
        override fun look() = call(ModelWire.LOOK, { }) { kotlinx.serialization.json.Json.parseToJsonElement(it.readString()!!) as kotlinx.serialization.json.JsonObject }
        override fun finish() = call(ModelWire.FINISH, { }) { }
        override fun take() = call(ModelWire.TAKE, { }) { r -> training = false; gymUser.compareAndSet(this@ModelRunner, null); val n = r.readInt(); SharedMemory.CREATOR.createFromParcel(r).use { m -> val from = m.mapReadOnly(); try { ByteArray(n).also { from.get(it) } } finally { SharedMemory.unmap(from) } } }
    }

    private val using get() = busy.get() > 0 || training

    /**
     * 从别的线程叫停正在算的那一次。算不停的，断开之后那边的进程会整个结束。
     * 模块的 STOP 不分是谁的，算的练的一起停。别的插件也在用时不能发：自己在练的改为提前收尾，自己在算的那一次由它算完，结果不要。
     */
    fun stop() {
        val shared = running.any { it !== this && it.using }
        val code = if (!using) null else if (!shared) ModelWire.STOP else if (training) ModelWire.FINISH else null
        if (code != null) door?.let { b -> val d = Parcel.obtain(); val r = Parcel.obtain(); try { b.transact(code, d, r, 0) } catch (_: Exception) { } finally { d.recycle(); r.recycle() } }
        running.remove(this)
        training = false; gymUser.compareAndSet(this, null)
        link?.let { try { c.unbindService(it) } catch (_: Exception) { } }; link = null; door = null
    }
    /** 运行结束时收尾。 */
    fun close() { stop(); synchronized(this) { free() } }
    /** 正在算的先算完，再关掉它。 */
    @Synchronized fun drop(m: Model) { try { call(ModelWire.CLOSE, { it.writeInt(m.id) }) { } } catch (_: Exception) { } }

    companion object {
        /** 模块一次只练一个。 */
        /** 正连着模块的插件。 */
        private val running = java.util.concurrent.ConcurrentHashMap.newKeySet<ModelRunner>()
        private val gymUser = java.util.concurrent.atomic.AtomicReference<ModelRunner?>()
        /** 界面靠这几个字认出「要先下载模块」，给出下载的入口。 */
        const val NAME = "模型运行模块"
        const val MISSING = "需先下载「$NAME」，插件才能在本机运行模型"
        const val OLD = "需将「$NAME」更新到 1.1.0 才能在本机训练，请在插件页更新"
        const val MAX_FILE = 1024L * 1024 * 1024
    }
}
