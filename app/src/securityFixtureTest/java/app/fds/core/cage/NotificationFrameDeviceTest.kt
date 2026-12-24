package app.fds.core.cage

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.tools.screen.FdsAccessibilityService
import app.fds.tools.screen.ReadScreenTool
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** 真实窗口：普通页面必须能读，拉开通知栏、弹出横幅必须能认出来。只用合成通知。 */
class NotificationFrameDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val ui = inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
    private val manager = ctx.getSystemService(NotificationManager::class.java)
    private fun sh(cmd: String) = ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes().toString(Charsets.UTF_8) }
    /** 模拟器慢，系统可能弹「应用无响应」盖住测试页面，与被测内容无关，关掉。 */
    private fun closeErrorDialog() {
        val root = FdsAccessibilityService.instance?.rootInActiveWindow?.takeIf { it.packageName?.toString() == "android" } ?: return
        for (id in listOf("android:id/aerr_wait", "android:id/aerr_close"))
            root.findAccessibilityNodeInfosByViewId(id).firstOrNull()?.let { it.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK); return }
    }
    private fun until(what: String, ms: Long = 15_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (ok()) return; closeErrorDialog(); Thread.sleep(200) }
        fail(what + " · " + FdsAccessibilityService.instance?.let { s -> s.rootInActiveWindow?.packageName.toString() + " " + NotificationFrame.layers(s) })
    }
    private fun front() = FdsAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString()
    private fun shotClear(): Boolean {
        val s = FdsAccessibilityService.instance!!
        val data = NotificationFrame.begin(s, front().orEmpty()).result(screenshot = true) {}
        return !NotificationFrame.visible(data)
    }

    @Before fun open() {
        check(ctx.packageName == "app.fds.android.securitytest")
        sh("pm grant " + ctx.packageName + " android.permission.POST_NOTIFICATIONS")
        sh("settings put secure enabled_accessibility_services " + ctx.packageName + "/" + FdsAccessibilityService::class.java.name)
        sh("settings put secure accessibility_enabled 1")
        until("accessibility service") { FdsAccessibilityService.instance?.rootInActiveWindow != null }
        sh("settings put global hide_error_dialogs 1")
        sh("wm dismiss-keyguard"); sh("cmd statusbar collapse")
        sh("am start -W -a android.settings.SETTINGS")
        until("settings in front", 40_000) { front() == "com.android.settings" }
    }

    @After fun close() {
        manager.cancelAll(); sh("cmd statusbar collapse"); sh("input keyevent 3")
        sh("settings put secure enabled_accessibility_services null"); sh("settings put secure accessibility_enabled 0")
        val end = System.currentTimeMillis() + 5000
        while (FdsAccessibilityService.instance != null && System.currentTimeMillis() < end) Thread.sleep(100)
    }

    @Test fun ordinaryPageIsReadableAndShadeAndBannerAreDetected() {
        val none = JsonObject(emptyMap())
        until("ordinary screenshot is clear") { shotClear() }
        // 设置页刚打开时还会连续报窗口变化，读屏会要求重读；和智能体一样重读几次
        var read: JsonObject? = null
        until("settings page can be read") {
            read = try { ReadScreenTool().execute(none) } catch (_: app.fds.core.tool.ToolException) { null }
            read != null
        }
        val page = read!!
        assertFalse("ordinary read withheld", NotificationFrame.visible(page))
        assertTrue(NotificationDelivery.effects("screen.read", none, Recipient.OWN_CLOUD_MODEL, page).isEmpty())

        manager.createNotificationChannel(NotificationChannel("frame", "frame", NotificationManager.IMPORTANCE_HIGH))
        manager.notify(7, Notification.Builder(ctx, "frame").setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("synthetic").setContentText("synthetic body").setCategory(Notification.CATEGORY_MESSAGE).build())
        until("banner is detected", 6000) { !shotClear() }
        until("banner leaves", 30_000) { shotClear() }

        sh("cmd statusbar expand-notifications")
        until("shade in front") { front() == NotificationFrame.SYSTEM_UI }
        assertFalse("shade screenshot", shotClear())
        assertFalse("shade nodes", NotificationFrame.nodes(FdsAccessibilityService.instance!!, front()))
        sh("cmd statusbar collapse")
        until("settings again") { front() == "com.android.settings" && shotClear() }
    }
}
