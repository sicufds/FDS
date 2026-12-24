package app.fds.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * 在系统 shell 那一端建的屏幕，给智能体单独用。只有画面和尺寸，不判断谁能用、用来做什么。
 * 连接一断就全部收掉，里面的应用跟着关闭，不会跳到用户眼前。
 */
@SuppressLint("PrivateApi", "WrongConstant", "DiscouragedPrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi")
internal object ShellScreens {
    private class One(val display: VirtualDisplay, val reader: ImageReader) { var last: Image? = null }
    private val all = HashMap<Int, One>()
    private val context by lazy { shellContext() }
    private val drain by lazy { Handler(HandlerThread("fds-frames").apply { start() }.looper) }

    /** 系统按包名核对身份：shell 只能用自己的名字。 */
    private fun shellContext(): Context {
        val got = CompletableFuture<Context>()
        Thread({
            try {
                @Suppress("DEPRECATION") if (Looper.getMainLooper() == null) Looper.prepareMainLooper() else Looper.prepare()
                val thread = Class.forName("android.app.ActivityThread"); val at = thread.getMethod("systemMain").invoke(null)
                val system = thread.getMethod("getSystemContext").invoke(at) as Context
                got.complete(object : ContextWrapper(system) {
                    override fun getPackageName() = SHELL
                    override fun getOpPackageName() = SHELL
                    override fun getApplicationContext(): Context = this
                    @androidx.annotation.RequiresApi(31) override fun getAttributionSource() = android.content.AttributionSource.Builder(android.os.Process.myUid()).setPackageName(SHELL).build()
                })
                Looper.loop()
            } catch (e: Throwable) { got.completeExceptionally(e) }
        }, "fds-screens").apply { isDaemon = true; start() }
        return got.get(10, TimeUnit.SECONDS)
    }

    /** 公开、只放自己的内容、收掉时里面的应用一起关、能触摸；有自己的焦点，不抢用户正在打的字。 */
    private fun flags(): Int = 1 or 8 or (1 shl 6) or (1 shl 8) or
        (if (Build.VERSION.SDK_INT >= 33) (1 shl 10) or (1 shl 11) or (1 shl 13) else 0) or (if (Build.VERSION.SDK_INT >= 34) 1 shl 14 else 0)

    @Synchronized fun open(w: Int, h: Int, dpi: Int): Int {
        require(w in 200..4000 && h in 200..4000 && dpi in 100..800) { "尺寸不对" }
        check(all.size < 2) { "屏幕已经够多了" }
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        val manager = DisplayManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(context)
        val display = try { manager.createVirtualDisplay("FDS", w, h, dpi, reader.surface, flags()) } catch (e: Throwable) { reader.close(); throw e }
        if (display == null) { reader.close(); error("系统没有给屏幕") }
        val id = display.display.displayId; val one = One(display, reader); all[id] = one
        // 画面要一直有人取走，不然应用会卡住；留最近一张
        reader.setOnImageAvailableListener({ r -> synchronized(this) { if (all[id] === one) try { r.acquireLatestImage()?.let { one.last?.close(); one.last = it } } catch (_: IllegalStateException) { } } }, drain)
        keyboardOff(id); return id
    }

    /** 不在那块屏幕上弹键盘，也不能弹到用户的屏幕上。 */
    private fun keyboardOff(id: Int) { try {
        val wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
        wm.javaClass.getMethod("setDisplayImePolicy", Int::class.java, Int::class.java).invoke(wm, id, 2)
    } catch (e: Throwable) { System.err.println("ime $e") } }

    /** 最近一张画面。空：还没有画过东西。 */
    fun frame(id: Int, quality: Int): ByteArray? {
        val bmp = synchronized(this) {
            val one = all[id] ?: throw java.io.IOException("屏幕已经关了"); val i = one.last ?: return null
            val p = i.planes[0]; val wide = Bitmap.createBitmap(p.rowStride / p.pixelStride, i.height, Bitmap.Config.ARGB_8888)
            p.buffer.rewind(); wide.copyPixelsFromBuffer(p.buffer)
            if (wide.width == i.width) wide else Bitmap.createBitmap(wide, 0, 0, i.width, i.height).also { wide.recycle() }
        }
        return java.io.ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(30, 95), it); bmp.recycle() }.toByteArray()
    }

    @Synchronized fun close(id: Int) { val one = all.remove(id) ?: return; try { one.display.release() } catch (_: Throwable) { }; try { one.last?.close(); one.reader.close() } catch (_: Throwable) { } }
    @Synchronized fun closeAll() { all.keys.toList().forEach(::close) }
    private const val SHELL = "com.android.shell"
}
