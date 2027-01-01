package app.fds.launcher

import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent

/**
 * 以系统 shell 身份运行一次就结束：替卡在「按下」的手指补发取消，见 [app.fds.tools.screen.StuckFingers]。
 * 每个参数是一组手指的编号（逗号分开），依次试；和系统记着的对不上时，系统不收，也没有别的影响。
 */
@android.annotation.SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi")
internal object LiftFingers {
    const val DONE = "lifted"
    fun groups(guess: List<Int>): List<List<Int>> = (listOf(guess.distinct().sorted()) + (2..10).map { (0 until it).toList() } + listOf(listOf(0))).filter { it.isNotEmpty() }.distinct()
    fun command(apk: String, guess: List<Int>) = "app_process -Djava.class.path=$apk /system/bin ${LiftFingers::class.java.name} " + groups(guess).joinToString(" ") { it.joinToString(",") }

    @JvmStatic fun main(args: Array<String>) {
        val at = Class.forName("android.hardware.input.InputManagerGlobal").getDeclaredMethod("getInstance").apply { isAccessible = true }.invoke(null)!!
        val put = at.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.java)
        for (ids in args.map { a -> a.split(',').map { it.toInt() } }) {
            val t = SystemClock.uptimeMillis(); val n = ids.size
            val e = MotionEvent.obtain(t, t, MotionEvent.ACTION_CANCEL, n, Array(n) { k -> MotionEvent.PointerProperties().apply { id = ids[k]; toolType = MotionEvent.TOOL_TYPE_FINGER } },
                Array(n) { MotionEvent.PointerCoords().apply { x = 1f; y = 1f; pressure = 1f; size = 1f } }, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            // 2：等系统处理完再回答收没收
            val ok = try { put.invoke(at, e, 2) == true } catch (_: Exception) { false } finally { e.recycle() }
            if (ok) { println("$DONE ${ids.joinToString(",")}"); return }
        }
        println("nothing")
    }
}
