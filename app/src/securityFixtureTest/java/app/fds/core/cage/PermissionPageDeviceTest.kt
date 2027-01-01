package app.fds.core.cage

import android.content.Context
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.test.platform.app.InstrumentationRegistry
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import app.fds.CageAccess
import app.fds.FdsTheme
import app.fds.MainActivity
import app.fds.PrincipalPage
import app.fds.Principals
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.kernel.SelfGuard
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** 真的打开权限页，换级别、保存，核对写进去的记录。不涉及身份验证。 */
class PermissionPageDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val prefs = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    private var saved: Map<String, String?> = emptyMap()
    private lateinit var page: MainActivity
    private val subject get() = "local:" + Principals.pinLocal(ctx).roleId

    @Before fun setUp() {
        check(ctx.packageName == "app.fds.android.securitytest")
        saved = listOf("cage_records_v1", "principal_policies").associateWith { prefs.getString(it, null) }
        prefs.edit().remove("cage_records_v1").remove("principal_policies").commit()
    }
    @After fun tearDown() {
        prefs.edit().apply { for ((k, v) in saved) if (v == null) remove(k) else putString(k, v) }.commit()
        if (::page.isInitialized) inst.runOnMainSync { page.finish() }
    }

    /** 系统会缓存界面内容。页面滚动后缓存可能是旧的，按旧位置点会一直失败，所以每次重新读。 */
    private fun fresh() { if (android.os.Build.VERSION.SDK_INT >= 34) inst.uiAutomation.clearCache() else inst.uiAutomation.let { it.serviceInfo = it.serviceInfo } }
    private fun find(text: String, exact: Boolean = false): AccessibilityNodeInfo? {
        fresh()
        fun visit(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            if (if (exact) n.text?.toString() == text else n.text?.contains(text) == true) return n
            for (i in 0 until n.childCount) visit(n.getChild(i))?.let { return it }
            return null
        }
        return visit(inst.uiAutomation.rootInActiveWindow)
    }
    private fun scroll(action: Int, n: AccessibilityNodeInfo? = inst.uiAutomation.rootInActiveWindow): Boolean = n != null &&
        // 只翻最外层的页面；里面横向滑动的选项条也能滚动，翻它们只会浪费时间
        (if (n.isScrollable) n.performAction(action) else (0 until n.childCount).any { scroll(action, n.getChild(it)) })
    private fun wait(text: String, exact: Boolean = false): AccessibilityNodeInfo {
        // 先等页面画出来，再从上往下、从下往上各找一遍
        val end = System.currentTimeMillis() + 90_000; val still = System.currentTimeMillis() + 6_000
        var action = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        while (System.currentTimeMillis() < end) {
            find(text, exact)?.let { return it }
            if (System.currentTimeMillis() > still && !scroll(action))
                action = if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD else AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            Thread.sleep(300)
        }
        val seen = ArrayList<String>()
        fun dump(n: AccessibilityNodeInfo?) { if (n == null || seen.size > 40) return; n.text?.let { seen.add(it.toString().take(30)) }; for (k in 0 until n.childCount) dump(n.getChild(k)) }
        val root = inst.uiAutomation.rootInActiveWindow; dump(root)
        throw AssertionError("not shown: $text; front=${root?.packageName} resumed=${page.hasWindowFocus()} finishing=${page.isFinishing} texts=$seen")
    }
    private fun click(text: String) {
        // 页面刷新时旧节点会失效，重新找再点
        repeat(8) {
            var n: AccessibilityNodeInfo? = wait(text, exact = true)
            while (n != null && !n.isClickable) n = n.parent
            // 只露出一条边、或滚动还没停的按钮点不中：先让它完整露出来，再重新找一次
            if (n != null) {
                n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id); inst.waitForIdleSync(); Thread.sleep(300)
                n = find(text, exact = true); while (n != null && !n.isClickable) n = n.parent
            }
            if (n != null && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { Thread.sleep(500); return }
            Thread.sleep(500)
        }
        fail("click $text: " + wait(text, exact = true))
    }

    @Test fun openPickLevelAndSave() {
        page = inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        inst.runOnMainSync { page.setContent { FdsTheme { var gone by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }; if (gone) androidx.compose.material3.Text("closed") else PrincipalPage(Principals.Principal(subject, "test", false)) { gone = true } } } }
        wait("信任级别")
        assertTrue("AI taps must be blocked while this page is open", SelfGuard.active())
        click("G · 日常"); wait("时限"); wait("添加应用"); wait("禁令")
        // 禁令点一次就生效，不用保存；还没保存的级别改动要留着，也不能跟着一起生效
        val (pkg, name) = app.fds.launcherApps(ctx).first { it.first != ctx.packageName }
        click("添加禁令"); wait("选择应用"); click(name); click("禁止「$name」"); wait("已生效，禁止：$name")
        CageAccess.record(ctx, subject)!!.let { assertEquals(setOf(Ban(Ban.ALL, Kind.APP, pkg)), it.bans); assertNull(it.level) }
        assertEquals(Level.Z, CageAccess.effective(ctx, subject))
        wait("时限"); wait("操作应用"); wait("手机文件"); wait("代码仓库"); wait("调整系统设置"); wait("联网与通知"); wait("特别授予"); wait("不再询问的工具")
        // 级别只是打了勾，还没保存：底部写明，直接返回要先问；选「不保存」就真的不生效
        wait("改动尚未生效"); inst.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        wait("改动尚未保存"); click("不保存"); wait("closed")
        assertEquals(Level.Z, CageAccess.effective(ctx, subject)); assertNull(CageAccess.record(ctx, subject)!!.level)
        // 暂停不用点保存
        inst.runOnMainSync { page.setContent { FdsTheme { androidx.compose.runtime.key(2) { PrincipalPage(Principals.Principal(subject, "test2", false)) {} } } } }
        click("暂停该智能体"); wait("全部操作已拒绝"); assertTrue(CageAccess.record(ctx, subject)!!.suspended)
        // 收紧立即保存，不需要确认；按钮一直在底部
        click("C · 仅对话"); click("保存"); wait("已保存")
        assertEquals(Level.CHAT, CageAccess.record(ctx, subject)!!.level); assertEquals(Level.CHAT, CageAccess.effective(ctx, subject))
        assertEquals(Principals.Level.CHAT, Principals.get(ctx, subject).level)
    }

    /** 换算结果页能打开，写明没有放宽，并能去到每个智能体。 */
    @Test fun resultOfTheSwitchIsShown() {
        page = inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        inst.runOnMainSync { page.setContent { FdsTheme { app.fds.SwitchReport {} } } }
        wait("换算结果"); wait("变更严格的两处"); wait("没有放宽任何一项")
    }
}
