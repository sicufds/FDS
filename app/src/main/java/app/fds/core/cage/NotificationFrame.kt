package app.fds.core.cage

import android.app.KeyguardManager
import android.graphics.Rect
import android.view.accessibility.AccessibilityWindowInfo as Window
import app.fds.tools.screen.FdsAccessibilityService
import java.lang.ref.WeakReference
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject

/**
 * 取得屏幕内容的那一刻，里面有没有通知。只有这里登记过的那一个结果对象才算「没有」；复制品、过期的一律按有处理。
 *
 * 依据：通知栏、横幅、锁屏通知都由系统界面（systemui）绘制。
 * - 读控件文字只来自当前活动窗口这一棵树：它不是系统界面、手机没锁屏，就不含通知。
 *   上面盖着状态栏、导航栏、悬浮球、键盘都不影响。
 * - 截图是整个画面：系统界面除了状态栏、导航栏这样的窄条，还占着一大块，或有来历不明的系统大窗口，就按有通知处理。
 * 不覆盖：应用自己页面里显示的通知内容（如系统设置的通知历史、桌面长按预览）。
 */
internal object NotificationFrame {
    const val SYSTEM_UI = "com.android.systemui"
    private val clear = ArrayList<WeakReference<JsonObject>>()
    @Synchronized fun visible(data: JsonObject): Boolean = clear.none { it.get() === data }

    /** 由可信代码登记：这个结果确定不含通知内容。 */
    @Synchronized fun markClear(data: JsonObject): JsonObject {
        clear.removeAll { it.get() == null }
        if (clear.size >= 128) clear.removeAt(0)
        clear.add(WeakReference(data))
        return data
    }

    /** thin：窄条，放不下一条通知。pkg 为空 = 读不到窗口属于谁。 */
    data class Layer(val type: Int, val pkg: String?, val thin: Boolean)

    internal fun nodesClear(unlocked: Boolean, pkg: String?): Boolean =
        unlocked && !pkg.isNullOrBlank() && !systemUi(pkg)

    private fun systemUi(pkg: String?) = TouchTarget.systemUi(pkg)

    internal fun edgeBar(left: Int, top: Int, right: Int, bottom: Int, width: Int, height: Int): Boolean =
        right > left && bottom > top && width > 0 && height > 0 &&
            ((left == 0 && right == width && (top == 0 || bottom == height)) ||
             (top == 0 && bottom == height && (left == 0 || right == width)))

    internal fun pixelsClear(unlocked: Boolean, pkg: String?, layers: List<Layer>): Boolean =
        nodesClear(unlocked, pkg) && layers.any { it.type == Window.TYPE_APPLICATION && it.pkg == pkg } && layers.none {
            !it.thin && (systemUi(it.pkg) || (it.pkg.isNullOrBlank() && it.type == Window.TYPE_SYSTEM)) }

    internal fun thin(width: Int, height: Int, bar: Int, density: Float): Boolean =
        minOf(width, height) <= bar + (24 * density).toInt()

    private fun unlockedSafely(s: FdsAccessibilityService) = try { unlocked(s) } catch (_: Exception) { false }

    private fun unlocked(s: FdsAccessibilityService) =
        s.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    internal fun layers(s: FdsAccessibilityService): List<Layer> {
        val res = s.resources
        val id = res.getIdentifier("status_bar_height", "dimen", "android")
        val bar = if (id > 0) res.getDimensionPixelSize(id) else (24 * res.displayMetrics.density).toInt()
        val display = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        requireNotNull(s.getSystemService(android.view.WindowManager::class.java)).defaultDisplay.getRealMetrics(display)
        return s.windows.map { w ->
            val r = Rect().also { w.getBoundsInScreen(it) }
            Layer(w.type, try { w.root?.packageName?.toString() } catch (_: Exception) { null },
                thin(r.width(), r.height(), bar, res.displayMetrics.density) &&
                edgeBar(r.left, r.top, r.right, r.bottom, display.widthPixels, display.heightPixels))
        }
    }

    /** 只读了 pkg 这个窗口的控件文字。 */
    fun nodes(s: FdsAccessibilityService, pkg: String?): Boolean =
        try { nodesClear(unlocked(s), pkg) } catch (_: Exception) { false }

    /** 截图最近一次被判为露出的原因（窗口类型与来源，不含内容），用于真机排查。 */
    @Volatile var why: String = ""; private set

    private fun pixels(s: FdsAccessibilityService): Boolean = try {
        val front = s.rootInActiveWindow?.packageName?.toString()
        val open = unlocked(s)
        val all = layers(s)
        pixelsClear(open, front, all).also { ok ->
            if (!ok) why = "unlocked=$open front=$front windows=" + all.joinToString(" ") { "${it.type}:${it.pkg}:" + if (it.thin) "thin" else "large" }
        }
    } catch (e: Exception) { why = e.javaClass.simpleName; false }

    /** 整个画面此刻没有通知、没有锁屏。连续看屏幕时用。 */
    fun screenClear(s: FdsAccessibilityService): Boolean = pixels(s)

    fun begin(service: FdsAccessibilityService, pkg: String): Probe = Probe(service, nodes(service, pkg), pixels(service))

    /** 截图前后各看一次。横幅至少停留几秒，夹在中间出现的会被后一次看到。 */
    class Probe(private val service: FdsAccessibilityService, private val nodesBefore: Boolean, private val pixelsBefore: Boolean) {
        fun result(screenshot: Boolean, build: JsonObjectBuilder.() -> Unit): JsonObject {
            val data = buildJsonObject(build)
            return if (nodesBefore && unlockedSafely(service) && (!screenshot || (pixelsBefore && pixels(service)))) markClear(data) else data
        }
    }
}
