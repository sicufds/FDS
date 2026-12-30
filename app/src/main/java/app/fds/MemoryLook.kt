package app.fds

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.Handler
import android.os.Looper
import java.util.Locale

/** FDS 自己占多少内存。只读；系统因内存不足关闭 FDS 时，靠它查是哪一部分占得多。 */
internal object MemoryLook {
    fun mb(kb: Long) = "${(kb + 512) / 1024} MB"
    /** 系统记下的、被结束前最后一次的占用。没有记到就不写。 */
    fun atExit(pssKb: Long, rssKb: Long) = if (pssKb > 0) "，当时占用 ${mb(pssKb)}" else if (rssKb > 0) "，当时占用约 ${mb(rssKb)}（含共享部分）" else ""

    private val PARTS = listOf("java-heap" to "程序数据", "native-heap" to "本机代码数据", "graphics" to "图形", "code" to "程序代码", "stack" to "线程", "private-other" to "其他", "system" to "系统共用及压缩存放")
    fun line(stats: Map<String, String>): String { fun kb(k: String) = stats["summary.$k"]?.toLongOrNull() ?: 0L
        return "占用 ${mb(kb("total-pss"))}（" + PARTS.map { it.second to kb(it.first) }.filter { it.second >= 1024 }.sortedByDescending { it.second }.joinToString("、") { it.first + " " + mb(it.second) } + "）" + kb("total-swap").let { if (it >= 1024) "，其中 ${mb(it)} 已由系统压缩存放" else "" } }

    /** 要花零点几秒，不在界面线程上用。 */
    fun now(c: Context): String = try {
        val m = Debug.MemoryInfo().also(Debug::getMemoryInfo); val all = ActivityManager.MemoryInfo().also { c.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        fun gb(b: Long) = String.format(Locale.US, "%.1f GB", b / 1073741824.0)
        "内存：FDS " + line(m.memoryStats) + "；线程 ${Thread.activeCount()} 个；内置浏览器页面 ${app.fds.browse.Browser.list().size} 个；手机可用 ${gb(all.availMem)}，共 ${gb(all.totalMem)}" + if (all.lowMemory) "，内存不足" else ""
    } catch (_: Exception) { "内存：未能读取" }

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var last = 0L
    /** 切到后台一分钟后记一次，半小时内不重复记。中途又打开过也没关系，写的是当时的数。 */
    fun left(app: FdsApp) { val t = System.currentTimeMillis(); if (t - last < 30 * 60_000L) return; last = t
        main.postDelayed({ Thread { try { app.log.add("【后台】切到后台 1 分钟后，" + now(app)) } catch (_: Exception) { } }.start() }, 60_000) }
}
