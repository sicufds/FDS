package app.fds.tools.screen

import android.accessibilityservice.GestureDescription
import android.content.Context
import android.os.Build
import android.os.Looper
import app.fds.launcher.LiftFingers
import app.fds.tools.shizuku.ShizukuShell
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * 安卓 17：无障碍手势同时按着两根以上手指时被打断（多半是用户碰了屏幕），系统自己发的取消对不上手指数，被自己丢掉，
 * 于是一直以为手指还按着，之后 FDS 的点击全都没有反应，却仍回报做完了。这里用高级权限补发一次对得上的取消。
 * 用户自己的触摸是另一个来源，不受影响。
 */
internal object StuckFingers {
    private val affected get() = Build.VERSION.SDK_INT >= 37
    private val line = Executors.newSingleThreadExecutor { r -> Thread(r, "fds-unstick").apply { isDaemon = true } }
    @Volatile private var job: Future<*>? = null
    /** 测试里换成别的办法。 */
    @Volatile internal var shell: ((String) -> String)? = null

    /** 手势里最多同时有几根手指。 */
    fun together(spans: List<Pair<Long, Long>>): Int = spans.maxOfOrNull { (at, _) -> spans.count { (from, to) -> at in from until to } } ?: 0
    fun together(g: GestureDescription) = together((0 until g.strokeCount).map { g.getStroke(it).run { startTime to startTime + maxOf(1, duration) } })

    /** 手势被取消时调用。count：当时按着几根。ids：按住的手指各自的编号，不知道就空着。 */
    fun cancelled(c: Context, count: Int, ids: List<Int>) {
        if (!affected || count < 2 && ids.all { it == 0 }) return
        val command = LiftFingers.command(c.applicationInfo.sourceDir, ids.ifEmpty { (0 until count).toList() })
        job = line.submit { try { val said = shell?.invoke(command) ?: ShizukuShell.lift(command); android.util.Log.i("FdsLive", "unstick: $said") } catch (_: Exception) { } }
    }
    /** 发下一个手势之前：等补发做完。 */
    fun settle() { val j = job ?: return; if (Looper.myLooper() == Looper.getMainLooper()) return; try { j.get(3, TimeUnit.SECONDS) } catch (_: Exception) { }; if (job === j) job = null }
    /** 没有高级权限、补发不了时，要告诉用户的话。 */
    val hint get() = if (affected && shell == null && !ShizukuShell.ready()) "。安卓 17 在多指操作被打断后，可能不再响应 FDS 的点击；如遇此情况，请在系统设置中关闭并重新开启 FDS 的无障碍服务，或开启高级权限后由 FDS 自动恢复" else ""
}
