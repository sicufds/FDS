package app.fds.core.cage

import android.app.UiAutomation
import android.content.Context
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.CageAccess
import app.fds.CageRuntime
import app.fds.FdsApp
import app.fds.Principals
import app.fds.RemoteCaller
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.execution.InMemoryAuditSink
import app.fds.core.execution.RequestCoordinator
import app.fds.core.policy.PolicyEngine
import app.fds.core.policy.StaticCapabilityChecker
import app.fds.core.tool.*
import app.fds.tools.screen.FdsAccessibilityService
import app.fds.tools.screen.guardedAction
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** 真实 Core、真实权限记录、真实窗口；工具是只计数的假工具，核对的是「有没有真的执行」。 */
class CageCoreDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val prefs = ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    private val core get() = (ctx.applicationContext as FdsApp).core
    private val runs = HashMap<String, Int>()
    private var saved: Map<String, String?> = emptyMap()
    private var n = 0

    private inner class Fake(id: String, private val work: () -> Unit = {}) : Tool {
        override val descriptor = ToolDescriptor(id = id, version = 1, name = id, description = id,
            inputSchema = buildJsonObject { put("type", "object"); put("properties", buildJsonObject {
                for (k in listOf("path", "package")) put(k, buildJsonObject { put("type", "string") }) }) }, risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
            approval = ApprovalMode.NEVER, timeoutMs = 5_000, readOnly = false)
        override fun describeAction(arguments: JsonObject) = descriptor.id
        override fun execute(arguments: JsonObject): JsonObject { runs.merge(descriptor.id, 1, Int::plus); work(); return JsonObject(emptyMap()) }
    }
    private val registry = ToolRegistry()
    private fun coordinator() = RequestCoordinator(registry, PolicyEngine(StaticCapabilityChecker(emptySet())), InMemoryAuditSink()).also { it.cage = core.coordinator.cage }
    private fun call(id: String, vararg a: Pair<String, String>) = ToolCall("cage-" + n++, id, JsonObject(a.associate { it.first to JsonPrimitive(it.second) }))
    private fun set(r: CageRecord, invalidate: Boolean = true) {
        val id = Principals.pinLocal(ctx).roleId
        assertTrue(prefs.edit().putString("cage_records_v1", JsonObject(mapOf("local:$id" to Cage.encode(r))).toString()).commit())
        if (invalidate) Principals.put(ctx, "local:$id", Principals.Policy())
    }
    private fun sh(cmd: String) = ParcelFileDescriptor.AutoCloseInputStream(inst.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        .executeShellCommand(cmd)).use { it.readBytes() }

    @Before fun setUp() {
        check(ctx.packageName == "app.fds.android.securitytest")
        saved = listOf("cage_records_v1", "principal_policies").associateWith { prefs.getString(it, null) }
        for (id in listOf("calc.eval", "fs.read", "fs.write", "screen.tap", "device.open_app", "shizuku.force_stop")) registry.register(Fake(id))
        assertNotNull("production coordinator must carry the gate", core.coordinator.cage)
        assertNotNull("helpers must use the same gate", core.newCoordinator().cage)
    }
    @After fun tearDown() {
        prefs.edit().apply { for ((k, v) in saved) if (v == null) remove(k) else putString(k, v) }.commit()
        sh("input keyevent 3"); sh("settings put secure enabled_accessibility_services null"); sh("settings put secure accessibility_enabled 0")
        // 等旧服务真正退出，免得下一个测试拿到它
        val end = System.currentTimeMillis() + 10_000
        while (FdsAccessibilityService.instance != null && System.currentTimeMillis() < end) Thread.sleep(100)
    }

    @Test fun approvalTaskGrantTighteningAndBansAreEnforcedByCore() {
        val c = coordinator()
        set(CageRecord(Level.Z, fallback = Level.CHAT))
        var pin = Principals.pinLocal(ctx)
        assertTrue(c.submit(call("calc.eval"), pin) is ToolResult.Success)
        val first = c.submit(call("fs.read", "path" to "Docs/x/a.txt"), pin)
        assertTrue("$first", first is ToolResult.PendingApproval); assertNull(runs["fs.read"])
        assertTrue(c.approveForTask(first.requestId) is ToolResult.Success); assertEquals(1, runs["fs.read"])
        assertTrue(c.submit(call("fs.write", "path" to "Docs/x/b.txt"), pin) is ToolResult.Success)
        assertTrue(c.submit(call("fs.write", "path" to "Other/b.txt"), pin) is ToolResult.PendingApproval)
        assertTrue(c.submit(call("shizuku.force_stop", "package" to "a.b"), pin) is ToolResult.Failure)

        // A task grant belongs to exactly one holder, never a second task of the same role.
        assertTrue(c.submit(call("fs.read", "path" to "Docs/x/c.txt"), Principals.pinLocal(ctx)) is ToolResult.PendingApproval)
        val changed = c.submit(call("fs.read", "path" to "Change/a.txt"), pin) as ToolResult.PendingApproval
        assertTrue(changed.cageAsk)
        // Simulate a level transition without revoking the pin, as on natural expiry.
        set(CageRecord(Level.G), invalidate = false)
        assertTrue("level-only change must leave identity live", pin.live())
        assertFalse("stale level accepted", c.approveForTask(changed.requestId) is ToolResult.Success)
        assertTrue(c.submit(call("fs.read", "path" to "Change/b.txt"), pin) is ToolResult.PendingApproval)
        set(CageRecord(Level.Z, fallback = Level.CHAT), invalidate = false)

        // 等待确认时用户收紧权限：批准也不能执行
        val waiting = c.submit(call("fs.read", "path" to "Late/a.txt"), pin) as ToolResult.PendingApproval
        set(CageRecord(Level.T, bans = setOf(Ban("ALL", Kind.FOLDER, "Late"))))
        assertFalse("explicit save must invalidate identity", pin.live())
        assertTrue("stale pin must not prompt", c.submit(call("calc.eval"), pin) is ToolResult.Failure)
        assertFalse(c.approve(waiting.requestId) is ToolResult.Success); assertEquals(1, runs["fs.read"])

        pin = Principals.pinLocal(ctx)
        assertTrue(c.submit(call("fs.read", "path" to "Late/a.txt"), pin) is ToolResult.Failure); assertEquals(1, runs["fs.read"])
        assertTrue(c.submit(call("fs.read", "path" to "Fine/a.txt"), pin) is ToolResult.Success)
        // 未配对的外部主体什么都不能做
        val ext = RemoteCaller.run { c.submitLegacyRelay(call("calc.eval"), subject = RequestCoordinator.Subject("ext:none", Any())) { true } }
        assertTrue(ext is ToolResult.Failure); assertEquals(1, runs["calc.eval"])
        val late = coordinator()
        var delivered = false
        val savedAfter = RequestCoordinator.afterRun
        val savedOutcome = RequestCoordinator.onOutcome
        val denied = try {
            RequestCoordinator.afterRun = { _, _ -> set(CageRecord(Level.CHAT)) }
            RequestCoordinator.onOutcome = { _, r -> if (r is ToolResult.Success) delivered = true }
            late.submit(call("calc.eval"), Principals.pinLocal(ctx))
        } finally {
            RequestCoordinator.afterRun = savedAfter
            RequestCoordinator.onOutcome = savedOutcome
        }
        assertEquals("executed exactly once before revocation", 2, runs["calc.eval"])
        assertFalse("observer received revoked data", delivered)
        assertTrue("caller received revoked data", denied is ToolResult.Failure)
    }

    /** 没在新权限页保存过级别的角色显示为 Z，就必须按 Z 询问；另一个智能体是 T 级也不影响它。 */
    @Test fun roleShownAsZAsksEvenBeforeItsFirstSave() {
        val id = "local:" + Principals.pinLocal(ctx).roleId
        assertTrue(prefs.edit().putString("cage_records_v1", JsonObject(mapOf("ext:other" to Cage.encode(CageRecord(Level.T)))).toString()).commit())
        Principals.put(ctx, id, Principals.Policy())
        assertEquals(Level.Z, app.fds.CageAccess.effective(ctx, id))
        val pin = Principals.pinLocal(ctx); val c = coordinator()
        val r = c.submit(call("device.open_app", "package" to "a.b"), pin)
        assertTrue("$r", r is ToolResult.PendingApproval && r.cageAsk); assertNull(runs["device.open_app"])
        assertTrue(c.approveForTask(r.requestId) is ToolResult.Success)
        assertTrue(c.submit(call("device.open_app", "package" to "a.b"), pin) is ToolResult.Success)
        assertTrue(c.submit(call("device.open_app", "package" to "c.d"), pin) is ToolResult.PendingApproval)
    }

    /** 旧的限时信任换算成 G：名单内直接用，名单外照问；到期就是 Z。旧的完全委托也是 G，列出的例外变成禁令。 */
    @Test fun oldTrustRunsAsTheLevelItShows() {
        val id = "local:" + Principals.pinLocal(ctx).roleId; val c = coordinator()
        fun read(path: String) = c.submit(call("fs.read", "path" to path), Principals.pinLocal(ctx))
        fun old(p: Principals.Policy) { prefs.edit().remove("cage_records_v1").commit(); Principals.put(ctx, id, p) }
        old(Principals.Policy(level = Principals.Level.TRUSTED, until = System.currentTimeMillis() + 600_000, folders = setOf("Fine")))
        assertEquals(Level.G, app.fds.CageAccess.effective(ctx, id))
        assertTrue(read("Fine/a.txt") is ToolResult.Success); assertTrue(read("Other/a.txt") is ToolResult.PendingApproval)
        old(Principals.Policy(level = Principals.Level.TRUSTED, until = System.currentTimeMillis() - 1, folders = setOf("Fine")))
        assertEquals(Level.Z, app.fds.CageAccess.effective(ctx, id)); assertTrue(read("Fine/a.txt") is ToolResult.PendingApproval)
        old(Principals.Policy(level = Principals.Level.DELEGATE, folders = setOf("Fine")))
        assertTrue(read("Fine/a.txt") is ToolResult.Failure); assertTrue(read("Other/a.txt") is ToolResult.PendingApproval)
        old(Principals.Policy())
    }

    @Test fun unreadableOldRulesStopEverythingUntilReset() {
        val id = "local:" + Principals.pinLocal(ctx).roleId
        prefs.edit().remove("cage_records_v1").commit()
        Principals.put(ctx, id, Principals.Policy(level = Principals.Level.ASK, mode = Principals.Mode.DENY, apps = setOf("not a package")))
        assertNull(app.fds.CageAccess.draft(ctx, id))
        assertTrue(coordinator().submit(call("calc.eval"), Principals.pinLocal(ctx)) is ToolResult.Failure); assertNull(runs["calc.eval"])
        // 用户有出路，而且重置只会更严
        assertEquals(listOf("not a package"), app.fds.CageAccess.reset(ctx, id))
        assertEquals(Level.CHAT, app.fds.CageAccess.draft(ctx, id)!!.level); assertEquals(Level.CHAT, app.fds.CageAccess.effective(ctx, id))
    }

    @Test fun rememberedGrantsMoveOnlyToTheOneMatchingPairing() {
        val before = prefs.getStringSet("agent_grants", null)?.toSet()
        try {
            app.fds.AgentGrants.clear(ctx)
            app.fds.AgentGrants.add(ctx, "Claude #abcd", "screen.tap"); app.fds.AgentGrants.add(ctx, "GPT #wxyz", "screen.tap")
            app.fds.AgentGrants.adopt(ctx, mapOf("abcd1111" to 0L, "wxyz1" to 0L, "wxyz2" to 0L))
            assertTrue(app.fds.AgentGrants.has(ctx, "ext:abcd1111", "screen.tap"))
            assertFalse(app.fds.AgentGrants.has(ctx, "ext:wxyz1", "screen.tap")); assertFalse(app.fds.AgentGrants.has(ctx, "ext:wxyz2", "screen.tap"))
            app.fds.AgentGrants.clear(ctx); app.fds.AgentGrants.add(ctx, "Claude #abcd", "screen.tap")
            app.fds.AgentGrants.adopt(ctx, mapOf("abcd2222" to System.currentTimeMillis() + 60_000)) // 授权早于这次配对
            assertFalse(app.fds.AgentGrants.has(ctx, "ext:abcd2222", "screen.tap"))
        } finally { prefs.edit().apply { if (before == null) remove("agent_grants") else putStringSet("agent_grants", before) }.commit() }
    }

    @Test fun redirectsObeySiteBansAndUnreadableScreensStayUsable() {
        set(CageRecord(Level.T, bans = setOf(Ban("ALL", Kind.SITE, "bad.example"))))
        val id = "local:" + Principals.pinLocal(ctx).roleId
        CageRuntime.withSources(ctx, id) {
            assertFalse(CageRuntime.siteAllowed("cdn.bad.example")); assertTrue(CageRuntime.siteAllowed("good.example"))
            val e = assertThrows(ToolException::class.java) { app.fds.tools.device.WebHop.next(java.net.URL("https://good.example/"), "https://cdn.bad.example/x") }
            assertEquals(ErrorCodes.TARGET_NOT_ALLOWED, e.code)
        }
        assertTrue("must not leak", CageRuntime.siteAllowed("cdn.bad.example"))
        // 有窗口读不出来：没有应用禁令时看前台应用，有禁令时不退让
        val only: (String) -> Boolean = { it == "a.app" }
        assertTrue(CageRuntime.Scope(emptySet(), only).allows(null, "a.app")); assertFalse(CageRuntime.Scope(emptySet(), only).allows(null, "b.app"))
        assertFalse(CageRuntime.Scope(setOf("x.y"), only).allows(null, "a.app"))
        // 默认不操作的应用：认出来就拦，认不出来时和没有禁令一样
        val soft = CageRuntime.Scope(emptySet(), setOf("com.tencent.mm"), null)
        assertTrue(soft.loose); assertFalse(soft.strict); assertTrue(soft.allows(null, null)); assertTrue(soft.allows(emptySet(), "a.app")); assertTrue(soft.allows(setOf("a.app")))
        assertFalse(soft.allows(null, "com.tencent.mm")); assertFalse(soft.allows(setOf("a.app", "com.tencent.mm"))); assertFalse(soft.permits("com.tencent.mm")); assertTrue(soft.permits("a.app"))
        assertFalse(CageRuntime.Scope(emptySet(), setOf("a.app"), only).allows(setOf("a.app")))
        // 认不出前面是什么应用、又没有禁令：照样能点，只拦默认不操作的那些
        val open = CageRuntime.scopeFor(ctx, id, Fake("screen.tap").descriptor, emptySet())!!
        assertTrue(open.loose); assertTrue(open.allows(null, null)); assertTrue(open.allows(null, "a.app")); assertTrue(open.permits("a.app")); assertFalse(open.allows(null, "com.tencent.mm"))
        CageRuntime.within(open) { assertTrue(CageRuntime.touchAllowed()); assertTrue(CageRuntime.nodeAllowed(null)); assertFalse(CageRuntime.nodeAllowed("com.tencent.mm")) }
    }

    /** 真的弹窗、真的点允许：同意之后这一步必须能执行。1.9.281 在真机上全部失败，就是漏了这条路。 */
    @Test fun approvingInTheRealPopupActuallyRunsTheStep() {
        sh("settings put global hide_error_dialogs 1"); sh("appops set " + ctx.packageName + " SYSTEM_ALERT_WINDOW allow")
        sh("settings put secure enabled_accessibility_services " + ctx.packageName + "/" + FdsAccessibilityService::class.java.name)
        sh("settings put secure accessibility_enabled 1"); sh("wm dismiss-keyguard"); sh("am start -W -a android.intent.action.DIAL")
        fun windows() = FdsAccessibilityService.instance?.windows.orEmpty().joinToString { "${it.type}:${it.root?.packageName}:focused=${it.isFocused}:active=${it.isActive}" }
        val end = System.currentTimeMillis() + 40_000
        while ((CageRuntime.visibleApps() ?: emptySet()).let { it.isEmpty() || ctx.packageName in it } && System.currentTimeMillis() < end) Thread.sleep(300)
        val front = CageRuntime.visibleApps(); assertNotNull("front ${windows()}", front)

        val approver = app.fds.OverlayApproval(ctx)
        fun press(label: String): Boolean {
            val until = System.currentTimeMillis() + 15_000
            while (System.currentTimeMillis() < until) {
                for (w in FdsAccessibilityService.instance?.windows.orEmpty()) {
                    val b = w.root?.findAccessibilityNodeInfosByText(label)?.firstOrNull { it.isClickable && it.text?.toString() == label }
                    if (b != null) { during = windows(); if (b.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true }
                }
                Thread.sleep(150)
            }
            return false
        }
        val c = coordinator()
        for (r in listOf(CageRecord(Level.Z, fallback = Level.CHAT), CageRecord(Level.G))) {
            set(r); val pin = Principals.pinLocal(ctx); val before = runs["screen.tap"] ?: 0
            val pending = c.submit(call("screen.tap"), pin); assertTrue("${r.level} $pending ${windows()}", pending is ToolResult.PendingApproval)
            var choice = -1
            val ask = Thread { choice = approver.askTask("screen.tap", "test", "test") }.also { it.start() }
            assertTrue("popup button; ${windows()}", press("允许")); ask.join(10_000); assertEquals(1, choice)
            // 不等弹窗消失干净，马上执行
            val done = c.approve(pending.requestId)
            assertTrue("${r.level}: $done | before=$front during=$during after=${windows()}", done is ToolResult.Success)
            assertEquals(before + 1, runs["screen.tap"])
        }
        // 勾上「本次任务不再询问」再点允许
        var ticked = -1
        val again = Thread { ticked = approver.askTask("screen.tap", "test", "test") }.also { it.start() }
        assertTrue("tick; ${windows()}", press("本次任务不再询问")); assertTrue("allow; ${windows()}", press("允许")); again.join(10_000); assertEquals(2, ticked)
        // 真的换了应用：仍然作废，并说清楚换成了什么
        val pending = c.submit(call("screen.tap"), Principals.pinLocal(ctx)) as ToolResult.PendingApproval
        sh("am start -W -a android.settings.SETTINGS"); Thread.sleep(2_000)
        val moved = c.approve(pending.requestId)
        assertTrue("$moved ${windows()}", moved is ToolResult.Failure && moved.message.contains("没有执行")); assertEquals(2, runs["screen.tap"])
    }
    private var during = ""

    @Test fun bannedAppOnScreenBlocksDecisionAndFinalTouch() {
        sh("settings put global hide_error_dialogs 1")
        sh("settings put secure enabled_accessibility_services " + ctx.packageName + "/" + FdsAccessibilityService::class.java.name)
        sh("settings put secure accessibility_enabled 1"); sh("wm dismiss-keyguard"); sh("am start -W -a android.settings.SETTINGS")
        val end = System.currentTimeMillis() + 40_000
        while (CageRuntime.visibleApps()?.contains("com.android.settings") != true && System.currentTimeMillis() < end) Thread.sleep(300)
        assertEquals(setOf("com.android.settings"), CageRuntime.visibleApps())

        // 名单外的应用不能因为被当成桌面而放行
        assertFalse("settings treated as home", CageRuntime.infrastructure(ctx)("com.android.settings"))
        val c = coordinator()
        fun tap() = c.submit(call("screen.tap"), Principals.pinLocal(ctx))
        fun expect(what: String, r: ToolResult, ok: Boolean) = assertTrue("$what: $r visible=${CageRuntime.visibleApps()}", ok)
        set(CageRecord(Level.T)); tap().let { expect("T", it, it is ToolResult.Success) }
        set(CageRecord(Level.G, lists = Lists(apps = setOf("a.b")))); tap().let { expect("G unlisted", it, it is ToolResult.PendingApproval) }
        set(CageRecord(Level.G, lists = Lists(apps = setOf("com.android.settings")))); tap().let { expect("G listed", it, it is ToolResult.Success) }
        set(CageRecord(Level.T, bans = setOf(Ban("ALL", Kind.APP, "com.android.settings"))))
        tap().let { expect("banned", it, it is ToolResult.Failure) }; assertEquals(2, runs["screen.tap"])
        c.submit(call("device.open_app", "package" to "com.android.settings"), Principals.pinLocal(ctx)).let {
            expect("open banned", it, it is ToolResult.Failure && it.code == ErrorCodes.TARGET_NOT_ALLOWED) }

        val bound = CageRuntime.Scope(emptySet()) { it == "a.app" }
        assertTrue(bound.allows(setOf("a.app")))
        assertFalse(bound.allows(setOf("a.app", "b.app")))
        assertFalse(bound.allows(null))
        // 判断之后才切到禁用应用：最终出口仍然拦下
        val root = FdsAccessibilityService.instance!!.rootInActiveWindow
        CageRuntime.within(CageRuntime.Scope(setOf("com.android.settings"), null)) {
            assertFalse("touchAllowed ${CageRuntime.visibleApps()}", CageRuntime.touchAllowed())
            assertFalse("node action", root!!.guardedAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS))
            assertFalse("swipe", FdsAccessibilityService.instance!!.swipeBetween(300f, 900f, 300f, 500f, 100))
        }
        assertTrue("scope must not leak", CageRuntime.touchAllowed())
    }

    /** 1.9.282 真机：点计算器时截图工具盖上来，点击落在它上面。顺带核对截图能存、能编码、FDS 的提示不挡识别。 */
    @Test fun coveredTapIsRefusedAndPicturesCanBeSent() {
        sh("settings put global hide_error_dialogs 1"); sh("appops set " + ctx.packageName + " SYSTEM_ALERT_WINDOW allow")
        sh("settings put secure enabled_accessibility_services " + ctx.packageName + "/" + FdsAccessibilityService::class.java.name)
        sh("settings put secure accessibility_enabled 1"); sh("wm dismiss-keyguard"); sh("cmd statusbar collapse"); sh("am start -W -a android.intent.action.DIAL")
        fun <T : Any> until(what: String, ms: Long = 30_000, get: () -> T?): T {
            val end = System.currentTimeMillis() + ms; var last: Throwable? = null
            while (System.currentTimeMillis() < end) { try { get()?.let { return it } } catch (e: ToolException) { last = e }; Thread.sleep(300) }
            throw AssertionError("$what: ${last?.message} front=${CageRuntime.visibleApps()} why=${NotificationFrame.why}")
        }
        val front = until("dialer", 40_000) { CageRuntime.visibleApps()?.takeIf { it.isNotEmpty() && ctx.packageName !in it && "com.android.settings" !in it } }
        val service = FdsAccessibilityService.instance!!
        val scope = CageRuntime.Scope(emptySet()) { it in front }

        val wm = ctx.getSystemService(android.view.WindowManager::class.java)
        val ball = java.util.concurrent.atomic.AtomicReference<android.view.View>()
        inst.runOnMainSync {
            val v = android.view.View(ctx).apply { setBackgroundColor(android.graphics.Color.RED) }
            wm.addView(v, android.view.WindowManager.LayoutParams(300, 300, android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, android.graphics.PixelFormat.OPAQUE)); ball.set(v)
        }
        try {
            val at = IntArray(2)
            CageRuntime.within(scope) {
                until("overlay noticed") { ball.get().getLocationOnScreen(at); CageRuntime.covered(ctx, listOf(at[0] + 150 to at[1] + 150))
                    // 浮窗刚加上时窗口清单可能还没更新，要等到认出来的确实是它
                    ?.takeIf { "FDS" in it } }
                val e = assertThrows(ToolException::class.java) { service.tapAt(at[0] + 150, at[1] + 150) }
                assertEquals(ErrorCodes.TARGET_NOT_ALLOWED, e.code)
                val beside = at[1] - 40   // 浮窗在屏幕中央，往上一点仍在应用里
                assertTrue("test point on screen: $beside", beside > 60)
                assertNull("beside it", CageRuntime.covered(ctx, listOf(at[0] + 150 to beside)))
                assertNotNull("outside every window", CageRuntime.covered(ctx, listOf(at[0] + 150 to 100_000)))
                // 滑动按起点算；多笔里有一笔的起点被盖住就整个不做
                assertThrows("swipe from it", ToolException::class.java) { service.swipeBetween(at[0] + 150f, at[1] + 150f, at[0] + 150f, beside.toFloat(), 100) }
                assertNotNull("one of several", CageRuntime.covered(ctx, listOf(at[0] + 150 to beside, at[0] + 150 to at[1] + 150)))
            }
            assertNull("no scope, no limit", CageRuntime.covered(ctx, listOf(at[0] + 150 to at[1] + 150)))
        } finally { inst.runOnMainSync { wm.removeViewImmediate(ball.get()) } }

        val none = JsonObject(emptyMap())
        app.fds.tools.screen.ScreenPrivacy.underCage(true) {
            app.fds.ScreenNotice.onTool(ctx, "screen.elements")
            val seen = until("elements") { app.fds.tools.screen.ScreenElementsTool().execute(none) }
            assertTrue("$seen", seen.getValue("count").jsonPrimitive.int > 0)
            val shot = until("capture") { app.fds.tools.screen.ScreenCaptureTool(ctx).execute(none) }
            assertFalse("a saved screenshot never shows notifications", NotificationFrame.visible(shot))
            assertNull("in-phone callers get no picture", app.fds.tools.screen.Pictures.take(shot))
            val path = shot.getValue("path").jsonPrimitive.content
            val file = app.fds.tools.device.CodeWorkspace.resolve(ctx, path); assertTrue(file.isFile)
            // 外部 AI 的工作区可能另设，只核对看图这一步：先绑定，再改文件，交出去的仍是执行时那一份
            val view = app.fds.Workspaces.withAgent(app.fds.Workspaces.currentId()) { RemoteCaller.run("test") {
                app.fds.tools.screen.ImageViewTool(ctx).execute(buildJsonObject { put("path", path) }) } }
            assertEquals(shot.getValue("width"), view.getValue("width"))
            file.writeText("changed after the check")
            assertNull("a replaced result carries nothing", app.fds.tools.screen.Pictures.take(JsonObject(view)))
            val (data, mime) = app.fds.tools.screen.Pictures.take(view)!!
            assertNull("only once", app.fds.tools.screen.Pictures.take(view))
            assertEquals("image/jpeg", mime); assertTrue(data.length in 1000..app.fds.tools.screen.Pictures.MAX_CHARS)
            val bytes = android.util.Base64.decode(data, android.util.Base64.NO_WRAP)
            val sent = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            // 只缩小，不放大：模拟器屏幕比 1024 小
            val longest = maxOf(shot.getValue("width").jsonPrimitive.int, shot.getValue("height").jsonPrimitive.int)
            assertEquals(minOf(1024, longest), maxOf(sent.width, sent.height))
            file.delete()
        }
    }

    /**
     * 创始人实测的越权：露米（Z 级，禁止 Claude）用 web.ask_ai 请 ChatGPT 打开 Claude，而 ChatGPT 的连接是 T 级、没有这条禁令。
     * 借更强的 AI 办事，不能超出自己的权限。
     */
    @Test fun askingAStrongerOutsideAiDoesNotLendItsPermissions() {
        val lumi = "local:" + Principals.pinLocal(ctx).roleId; val gpt = "ext:gpt1"; val claude = "com.anthropic.claude"
        val old = prefs.getString("on_behalf_v1", null); val lease = Any(); val pairing = app.fds.relay.ExternalPairing.current
        fun decide(id: String, vararg a: Pair<String, String>) = CageRuntime.decide(ctx, gpt, lease, Fake(id).descriptor, call(id, *a).arguments)
        try {
            app.fds.relay.ExternalPairing.current = object : app.fds.relay.ExternalPairing by pairing { override fun connections() = listOf(app.fds.relay.ExternalPairing.Conn("gpt1", "ChatGPT", 0L, 0L)) }
            assertTrue(prefs.edit().remove("on_behalf_v1").putString("cage_records_v1", JsonObject(mapOf(
                lumi to Cage.encode(CageRecord(Level.Z, fallback = Level.CHAT, bans = setOf(Ban(Ban.ALL, Kind.APP, claude)))), gpt to Cage.encode(CageRecord(Level.T)))).toString()).commit())
            for (p in listOf(lumi, gpt)) Principals.put(ctx, p, Principals.Policy())
            assertEquals(CageGate.Verdict.DIRECT, decide("device.open_app", "package" to claude).verdict)
            // 提问的过程中：被禁止的直接拒绝，没被禁止但要问的改为每次都问
            app.fds.CageRuntime.calledBy(lumi, lease) { app.fds.OnBehalf.asking(ctx, "chatgpt", 1_000, { _: Int -> true }) {
                decide("device.open_app", "package" to claude).let { assertEquals(it.reason, CageGate.Verdict.DENY, it.verdict); assertTrue(it.reason, "帮忙" in it.reason && "用户禁止" in it.reason) }
                decide("device.open_app", "package" to "com.example.other").let { assertEquals(it.reason, CageGate.Verdict.ASK, it.verdict); assertTrue(it.grants.isEmpty()); assertTrue("帮忙" in it.note) }
                assertEquals(CageGate.Verdict.DIRECT, decide("calc.eval").verdict); 1 } }
            // 回答刚取回来的一小段时间仍然算
            assertEquals(CageGate.Verdict.DENY, decide("device.open_app", "package" to claude).verdict)
            prefs.edit().remove("on_behalf_v1").commit(); assertEquals(CageGate.Verdict.DIRECT, decide("device.open_app", "package" to claude).verdict)
            // 它问的是别家的 AI，与这个连接无关；在 ChatGPT 的应用里点按，也算在请它帮忙
            app.fds.OnBehalf.touching(ctx, lumi, setOf("tv.danmaku.bili")); assertEquals(CageGate.Verdict.DIRECT, decide("device.open_app", "package" to claude).verdict)
            app.fds.OnBehalf.touching(ctx, lumi, setOf("com.openai.chatgpt")); assertEquals(CageGate.Verdict.DENY, decide("device.open_app", "package" to claude).verdict)
            // 自己问自己不受影响；记录坏了先拒绝一次，之后恢复
            prefs.edit().remove("on_behalf_v1").commit(); app.fds.OnBehalf.touching(ctx, gpt, setOf("com.openai.chatgpt")); assertEquals(CageGate.Verdict.DIRECT, decide("device.open_app", "package" to claude).verdict)
            prefs.edit().putString("on_behalf_v1", "坏").commit(); assertEquals(CageGate.Verdict.DENY, decide("calc.eval").verdict); assertEquals(CageGate.Verdict.DIRECT, decide("calc.eval").verdict)
        } finally { app.fds.relay.ExternalPairing.current = pairing; prefs.edit().apply { if (old == null) remove("on_behalf_v1") else putString("on_behalf_v1", old) }.commit() }
    }

    /** ban 域：对所有智能体、所有级别生效，外部 AI 也一样；记录坏了全部停用，不能当成没有禁令。 */
    @Test fun commonBansCoverEveryAgentAtEveryLevel() {
        val me = "local:" + Principals.pinLocal(ctx).roleId; val gpt = "ext:gpt1"; val key = "cage_ban_all_v1"
        val old = prefs.getString(key, null); val pairing = app.fds.relay.ExternalPairing.current
        fun v(who: String, id: String, vararg a: Pair<String, String>) = CageRuntime.decide(ctx, who, Any(), Fake(id).descriptor, call(id, *a).arguments).verdict
        val claude = "com.anthropic.claude"; val secret = "/storage/emulated/0/Secret/a.txt"
        try {
            app.fds.relay.ExternalPairing.current = object : app.fds.relay.ExternalPairing by pairing { override fun connections() = listOf(app.fds.relay.ExternalPairing.Conn("gpt1", "ChatGPT", 0L, 0L)) }
            assertTrue(prefs.edit().remove(key).remove("on_behalf_v1").putString("cage_records_v1", JsonObject(listOf(me, gpt).associateWith { Cage.encode(CageRecord(Level.T)) }).toString()).commit())
            for (p in listOf(me, gpt)) Principals.put(ctx, p, Principals.Policy())
            for (p in listOf(me, gpt)) { assertEquals(CageGate.Verdict.DIRECT, v(p, "device.open_app", "package" to claude)); assertEquals(CageGate.Verdict.DIRECT, v(p, "fs.read", "path" to secret)) }
            val before = CageAccess.generation(gpt)
            assertTrue(CageAccess.addCommonBans(ctx, setOf(Ban(Ban.ALL, Kind.APP, claude), Ban(Ban.ALL, Kind.FOLDER, "Secret"))))
            assertNotEquals("running work must be dropped", before, CageAccess.generation(gpt))
            for (p in listOf(me, gpt)) {
                assertEquals(CageGate.Verdict.DENY, v(p, "device.open_app", "package" to claude))
                for (id in listOf("fs.read", "fs.write")) assertEquals(id, CageGate.Verdict.DENY, v(p, id, "path" to secret))
                assertEquals(CageGate.Verdict.DIRECT, v(p, "device.open_app", "package" to "com.example.other")); assertEquals(CageGate.Verdict.DIRECT, v(p, "fs.read", "path" to "/storage/emulated/0/Download/a.txt"))
                // 不写进各自的记录：权限页显示的、保存的仍是它自己的
                assertTrue(CageAccess.record(ctx, p)!!.bans.isEmpty())
            }
            prefs.edit().putString(key, "坏").commit(); assertNull(CageAccess.commonBans(ctx))
            for (p in listOf(me, gpt)) assertEquals(CageGate.Verdict.DENY, v(p, "calc.eval"))
            assertFalse(CageAccess.addCommonBans(ctx, setOf(Ban(Ban.ALL, Kind.APP, claude))))
        } finally { app.fds.relay.ExternalPairing.current = pairing; prefs.edit().apply { if (old == null) remove(key) else putString(key, old) }.commit() }
    }

    /** 默认禁令：新装就有，用户解除过的不会自己回来，恢复立即生效，正在跑的任务要作废。 */
    @Test fun declinedAppsFollowTheUsersChoice() {
        val key = "cage_declined_lifted_v1"; val old = prefs.getStringSet(key, null)?.toSet(); val wx = "com.tencent.mm"; val me = "local:" + Principals.pinLocal(ctx).roleId
        fun v(id: String) = CageRuntime.decide(ctx, me, Any(), Fake(id).descriptor, call(id, "package" to wx).arguments).verdict
        try {
            assertTrue(prefs.edit().remove(key).remove("cage_ban_all_v1").putString("cage_records_v1", JsonObject(mapOf(me to Cage.encode(CageRecord(Level.T)))).toString()).commit())
            Principals.put(ctx, me, Principals.Policy())
            assertTrue(wx in CageAccess.declined(ctx)); assertEquals(CageGate.Verdict.DIRECT, v("device.open_app"))
            assertFalse(CageAccess.canRequest(ctx, me, Lists(apps = setOf(wx)))); assertTrue(CageAccess.canRequest(ctx, me, Lists(apps = setOf("a.app"))))
            assertTrue(prefs.edit().putStringSet(key, setOf(wx)).commit()); assertFalse(wx in CageAccess.declined(ctx)); assertTrue("com.taobao.taobao" in CageAccess.declined(ctx))
            assertTrue(CageAccess.canRequest(ctx, me, Lists(apps = setOf(wx))))
            val before = CageAccess.generation(me); assertTrue(CageAccess.restoreDeclined(ctx, wx)); assertTrue(wx in CageAccess.declined(ctx)); assertNotEquals(before, CageAccess.generation(me))
            assertTrue(prefs.edit().putString(key, "坏").commit()); assertTrue(wx in CageAccess.declined(ctx))
        } finally { prefs.edit().apply { if (old == null) remove(key) else putStringSet(key, old) }.commit() }
    }

    /** 没看到弹窗不等于拒绝：弹窗收起后任务停在这一步，用户点了通知才接着做；按停止当场结束；一直没人理就算没同意。 */
    @Test fun aMissedPopupKeepsTheTaskWaiting() {
        val ui = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
        if (android.os.Build.VERSION.SDK_INT >= 33) ui.grantRuntimePermission(ctx.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        assertTrue(app.fds.HeldApprovals.canShow(ctx))
        val held = app.fds.HeldApprovals.requests; val approver = app.fds.OverlayApproval(ctx, 1)
        fun ask(then: (Int) -> Unit): Int {
            var got = -9; val t = Thread { got = approver.askTask("fs.move", "移动 3 个文件", "下载文件夹") }.apply { start() }
            val until = android.os.SystemClock.elapsedRealtime() + 20_000; var item = held.waiting(app.fds.HeldApprovals.TASK)
            while (item == null && android.os.SystemClock.elapsedRealtime() < until) { Thread.sleep(50); item = held.waiting(app.fds.HeldApprovals.TASK) }
            assertNotNull("popup was treated as an answer: $got", item); assertTrue(t.isAlive); assertFalse(app.fds.core.kernel.SelfGuard.active())
            then(item!!.id); t.join(5_000); assertFalse("still waiting", t.isAlive); assertNull(held.waiting(app.fds.HeldApprovals.TASK)); return got
        }
        assertEquals(app.fds.ApprovalCard.ALLOW, ask { held.answer(it, app.fds.ApprovalCard.ALLOW) })
        assertEquals(app.fds.ApprovalCard.ALLOW_CHECKED, ask { held.answer(it, app.fds.ApprovalCard.ALLOW_CHECKED) })
        assertEquals(app.fds.ApprovalCard.DENY, ask { held.answer(it, app.fds.ApprovalCard.DENY) })
        assertEquals(app.fds.ApprovalCard.DENY, ask { approver.abort() })
        // 按停止时弹窗还在：不用等到时间
        val slow = app.fds.OverlayApproval(ctx, 60); var got = -9; val t = Thread { got = slow.askTask("fs.move", "移动 3 个文件", "下载文件夹") }.apply { start() }
        Thread.sleep(1_500); assertTrue(t.isAlive); slow.abort(); t.join(5_000); assertFalse(t.isAlive); assertEquals(app.fds.ApprovalCard.DENY, got)
    }
}
