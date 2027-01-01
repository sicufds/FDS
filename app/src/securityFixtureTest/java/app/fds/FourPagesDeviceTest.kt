package app.fds

import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** 底部四页：每项功能都在，旧的直达地址都能打开并能返回；顺便截图，供人工核对版面。 */
class FourPagesDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation(); private val ctx = inst.targetContext; private val ui = inst.uiAutomation
    private val p = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE); private lateinit var page: MainActivity
    private fun sh(c: String) = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(c)).use { String(it.readBytes()) }

    @Before fun setUp() { check(ctx.packageName == "app.fds.android.securitytest"); p.edit().putBoolean("terms_ok", true).putBoolean("onboarded", true).remove("cage_switch_report_v1").commit(); Changelog.markSeen(ctx)
        sh("wm size 1080x2340"); sh("wm density 440"); sh("wm dismiss-keyguard"); sh("mkdir -p /data/local/tmp/fds-shots") }
    @After fun clean() { if (::page.isInitialized) inst.runOnMainSync { page.finish() }; sh("settings put system font_scale 1.0"); sh("wm size reset"); sh("wm density reset"); inst.runOnMainSync { Look.set(ctx, "paper") } }

    private fun roots(): List<AccessibilityNodeInfo> { if (android.os.Build.VERSION.SDK_INT >= 34) ui.clearCache() else ui.serviceInfo = ui.serviceInfo; return ui.windows.mapNotNull { it.root }.filter { it.packageName == ctx.packageName }.ifEmpty { listOfNotNull(ui.rootInActiveWindow) } }
    private fun find(t: String, n: AccessibilityNodeInfo?): AccessibilityNodeInfo? { if (n == null) return null; if (n.text?.toString() == t || n.contentDescription?.toString() == t) return n; for (i in 0 until n.childCount) find(t, n.getChild(i))?.let { return it }; return null }
    private fun find(t: String) = roots().firstNotNullOfOrNull { find(t, it) }
    private fun texts(n: AccessibilityNodeInfo?, to: MutableList<String>) { if (n == null) return; n.text?.let { to.add(it.toString().take(24)) }; for (i in 0 until n.childCount) texts(n.getChild(i), to) }
    private fun scroll(n: AccessibilityNodeInfo?, a: Int): Boolean = n != null && (if (n.isScrollable) n.performAction(a) else (0 until n.childCount).any { scroll(n.getChild(it), a) })
    private fun top() { repeat(8) { if (roots().none { scroll(it, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) }) return; Thread.sleep(150) } }
    private fun see(t: String, ms: Long = 15_000): AccessibilityNodeInfo { val end = System.currentTimeMillis() + ms; var still = 0
        while (System.currentTimeMillis() < end) { find(t)?.let { return it }; if (++still > 6) { if (roots().none { scroll(it, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) }) { top(); still = 0 } }; Thread.sleep(250) }
        val l = ArrayList<String>(); roots().forEach { texts(it, l) }; throw AssertionError("not shown: $t; $l") }
    private fun tap(t: String) { var n: AccessibilityNodeInfo? = see(t); while (n != null && !n.isClickable) n = n.parent; assertNotNull("no button: $t", n); n!!.performAction(AccessibilityNodeInfo.ACTION_CLICK); Thread.sleep(700) }
    private fun tab(t: String) { val n = roots().firstNotNullOfOrNull { r -> all(r).firstOrNull { it.isClickable && it.isSelected.let { true } && (0 until it.childCount).any { k -> it.getChild(k)?.text?.toString() == t } } } ?: see(t); n.performAction(AccessibilityNodeInfo.ACTION_CLICK); Thread.sleep(700) }
    private fun all(n: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> = if (n == null) emptyList() else listOf(n) + (0 until n.childCount).flatMap { all(n.getChild(it)) }
    private fun back() { ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK); Thread.sleep(800) }
    private fun start() { page = inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) as MainActivity; Thread.sleep(1_500) }
    private val inside = linkedMapOf(
        "智能体" to listOf("权限管理", "外部 AI 连接", "我的设备", "AI 团队", "记忆"),
        "行动" to listOf("任务", "记录", "定时任务"),
        "工具" to listOf("插件与扩展", "Python 工作台", "内置浏览器", "我的工具", "专注台", "GitHub", "编程环境与开发模式"),
        "本机" to listOf("系统授权", "密钥", "全局禁令", "隐私", "账号、安全与备份", "清空记忆", "我的文件", "直接编辑手机文件", "存储占用与上限", "外观与通用", "帮助与关于"))

    @Test fun everythingIsInItsPlace() {
        start(); for ((t, l) in inside) { tab(t); for (x in l) see(x); top() }
        tab("行动"); tap("记录"); for (x in listOf("实时终端", "任务日记", "收集箱", "回收站", "文件改动", "已拦截")) see(x)
        // 子页返回后，仍在原来那一页
        tab("本机"); tap("外观与通用"); see("拟人化点击滑动"); back(); see("帮助与关于"); tap("帮助与关于"); see("新手引导"); back(); see("全局禁令")
        tab("智能体"); tap("权限管理"); see("BAN · 全局禁令", 20_000); back(); see("AI 团队")
    }

    @Test fun oldAddressesStillOpen() {
        start(); val shows = mapOf("act" to "行动", "chat" to "智能体", "records" to "实时终端", "me" to "本机", "tools" to "插件与扩展", "toolbox" to "权限管理", "system" to "所有文件访问", "shizuku" to "高级权限", "term" to "实时终端", "gh" to "前往 GitHub 获取令牌", "wf" to "定时任务", "webtools" to "我的工具", "team" to "AI 团队", "memory" to "记忆")
        for (id in FdsNav.PAGES.keys) { inst.runOnMainSync { FdsNav.open(ctx, id) }; Thread.sleep(1_500); shows[id]?.let { see(it) }
            assertEquals("$id: front", ctx.packageName, roots().firstOrNull()?.packageName?.toString()); android.util.Log.i("FdsLive", "NOTICE nav $id ok") }
    }

    /** 浅色、深色、大字体各看一遍。图片由测试流程取出。 */
    @Test fun pictures() {
        for ((name, mode, scale) in listOf(Triple("light", "paper", "1.0"), Triple("dark", "night", "1.0"), Triple("big", "paper", "1.3"))) {
            sh("settings put system font_scale $scale"); inst.runOnMainSync { Look.set(ctx, mode) }; start()
            fun shot(n: String) { inst.waitForIdleSync(); Thread.sleep(600); val f = "/data/local/tmp/fds-shots/$name-$n.png"; sh("screencap -p $f"); android.util.Log.i("FdsLive", "NOTICE shot $name-$n " + sh("stat -c %s $f").trim()) }
            for ((k, t) in inside.keys.withIndex()) { tab(t); top(); shot("$k"); if (roots().any { scroll(it, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) }) shot("$k-more"); top() }
            tab("行动"); tap("记录"); shot("1-records"); tab("智能体"); tap("权限管理"); shot("0-rights"); back(); tab("本机"); tap("系统授权"); shot("3-system"); back()
            inst.runOnMainSync { page.finish() }
        }
    }
}
