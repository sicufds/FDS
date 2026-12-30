package app.fds

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** 一键设置：点一次开始，系统页面一项接一项自己打开；开好的打勾，没开的不反复打开。 */
class KeepSetupDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val c = inst.targetContext
    private lateinit var page: MainActivity
    private fun sh(s: String) = ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(s)).use { String(it.readBytes()) }
    private fun root() = run { if (android.os.Build.VERSION.SDK_INT >= 34) inst.uiAutomation.clearCache(); inst.uiAutomation.rootInActiveWindow }
    private fun texts(n: AccessibilityNodeInfo? = root()): List<AccessibilityNodeInfo> = if (n == null) emptyList() else (if (n.text != null) listOf(n) else emptyList()) + (0 until n.childCount).flatMap { texts(n.getChild(it)) }
    private fun seen() = "前台=${root()?.packageName} " + texts().take(40).map { it.text }
    private fun until(what: String, ok: () -> Boolean) { val end = System.currentTimeMillis() + 40_000; while (!ok()) { if (System.currentTimeMillis() > end) throw AssertionError("$what；" + seen()); Thread.sleep(300) } }
    private fun has(t: String) = texts().any { t in it.text }
    private fun click(t: String) { until("没有显示：$t") { texts().any { it.text.toString() == t } }
        var n: AccessibilityNodeInfo? = texts().first { it.text.toString() == t }; while (n != null && !n.isClickable) n = n.parent
        assertTrue(n != null && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) }
    private fun outside() = root()?.packageName?.toString().let { it != null && it != c.packageName }
    /** 系统页面可能有两层，退到回来为止。 */
    private fun back() { until("没有返回 FDS") { if (outside()) { inst.uiAutomation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); Thread.sleep(1200) }; !outside() } }

    @After fun clean() { if (::page.isInitialized) inst.runOnMainSync { page.finish() }; sh("dumpsys deviceidle whitelist -" + c.packageName); sh("appops set ${c.packageName} SYSTEM_ALERT_WINDOW default") }

    @Test fun oneTapWalksThroughWhatIsMissing() {
        check(c.packageName == "app.fds.android.securitytest")
        if (android.os.Build.VERSION.SDK_INT >= 33) inst.uiAutomation.grantRuntimePermission(c.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        sh("dumpsys deviceidle whitelist +" + c.packageName); sh("appops set ${c.packageName} SYSTEM_ALERT_WINDOW deny"); Thread.sleep(1500)
        val want = KeepSetup.look(c).associate { it.id to it.done }
        assertEquals(mapOf("post" to true, "battery" to true, "overlay" to false, "a11y" to false), want)
        page = inst.startActivitySync(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        inst.runOnMainSync { page.setContent { FdsTheme { androidx.compose.material3.Surface { KeepSetupPanel {} } } } }
        until("缺项没有列出") { has("✕ 悬浮窗") && has("✓ 通知") && has("✕ 无障碍服务") }

        click("开始设置")
        until("没有打开悬浮窗设置") { outside() }
        sh("appops set ${c.packageName} SYSTEM_ALERT_WINDOW allow"); Thread.sleep(800); back()
        // 不用再点：自己接着打开无障碍
        until("没有自动进入下一项") { outside() }
        back()
        // 无障碍没开：不反复打开，停在页面上
        until("没有结束") { has("开始设置") }
        Thread.sleep(3000); assertFalse(seen(), outside())
        assertTrue(seen(), has("✓ 悬浮窗") && has("✕ 无障碍服务") && has("有 1 项需要设置"))
    }
}
