package app.fds.launcher

import android.os.SystemClock
import android.view.InputEvent
import android.view.MotionEvent

/** 由 shell 运行：给卡在按下状态的手指补发取消或抬起。参数：cancel0 / cancel / up，然后是「编号:横:竖」。只在测试里用。 */
object Unstick {
    @JvmStatic fun main(args: Array<String>) {
        val at = Class.forName("android.hardware.input.InputManagerGlobal").getDeclaredMethod("getInstance").apply { isAccessible = true }.invoke(null)
        val put = at.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.java)
        val all = args.drop(1).map { it.split(':').map(String::toInt) }; val t = SystemClock.uptimeMillis()
        fun send(act: Int, l: List<List<Int>>, flags: Int) { val e = MotionEvent.obtain(t, SystemClock.uptimeMillis(), act, l.size, Array(l.size) { n -> MotionEvent.PointerProperties().apply { id = l[n][0]; toolType = MotionEvent.TOOL_TYPE_FINGER } },
            Array(l.size) { n -> MotionEvent.PointerCoords().apply { x = l[n][1].toFloat(); y = l[n][2].toFloat(); pressure = 1f; size = 1f } }, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, flags)
            println("${args[0]} $act " + try { put.invoke(at, e, 2) } catch (x: Throwable) { generateSequence(x) { it.cause }.last().toString() }) }
        when (args[0]) { "cancel0" -> send(MotionEvent.ACTION_CANCEL, all, 0); "cancel" -> send(MotionEvent.ACTION_CANCEL, all, 0x20)
            else -> for (n in all.size downTo 1) send(if (n == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP or ((n - 1) shl 8), all.take(n), 0) }
    }
}
