package app.fds.core.cage

import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.cage.CageNetworkPolicy.Decision
import app.fds.core.cage.CageNetworkPolicy.Effect
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class NotificationDeliveryTest {
    @Test fun realEndpointOnly() {
        assertEquals("api.a.com", NotificationDelivery.host("https://API.A.COM:443/v1?q=api.b.com"))
        assertEquals("other.example", NotificationDelivery.host("https://other.example/api.a.com"))
        for (u in listOf("https://paired", "https://paired.", "http://api.a.com", "https://api.a.com@b.com", "api.a.com", "https://a..b", "https://a.com:99999"))
            assertNull(u, NotificationDelivery.host(u))
    }

    @Test fun approvedHostsAreDistinct() {
        val r = CageRecord(Level.G, e3Providers = setOf("api.a.com", "api.b.com"))
        fun snap(host: String) = Cage.snapshot("local:a", true, r, Level.G, CageClock(1, 0), false,
            true, true, false, false, host)
        val a = snap("api.a.com")
        val b = snap("api.b.com")
        assertTrue(a.providerApproved && b.providerApproved)
        assertNotEquals(a, b)
        assertEquals(Decision.LOCAL_E3_REQUIRED, CageNetworkPolicy.check(a.copy(effectiveLevel = Level.T),
            setOf(Effect.FORWARD_NOTIFICATION, Effect.FORWARD_TO_PROVIDER)))
    }

    private val sys = NotificationFrame.SYSTEM_UI
    private fun layer(type: Int, pkg: String?, thin: Boolean = false) = NotificationFrame.Layer(type, pkg, thin)

    @Test fun onlyEdgeSpanningBarsCanBeIgnored() {
        assertTrue(NotificationFrame.edgeBar(0, 0, 1080, 90, 1080, 2400))
        assertTrue(NotificationFrame.edgeBar(0, 2350, 1080, 2400, 1080, 2400))
        assertFalse(NotificationFrame.edgeBar(40, 0, 1040, 90, 1080, 2400))
        assertFalse(NotificationFrame.edgeBar(0, 100, 1080, 190, 1080, 2400))
        assertFalse(NotificationFrame.edgeBar(0, 0, 1080, 0, 1080, 2400))
        assertFalse(NotificationFrame.nodesClear(true, "com.vendor.systemui"))
        assertFalse(NotificationFrame.pixelsClear(true, "a.b", listOf(layer(3, sys, true))))
    }

    private fun after(id: String, keyboard: Boolean = false, vararg args: Pair<String, String>) =
        NotificationDelivery.after(id, JsonObject(args.associate { it.first to JsonPrimitive(it.second) }), keyboard)

    @Test fun navigationStillWorksAfterReadingNotifications() {
        // 读完通知至少要能收起通知栏、打开应用、问用户，否则任务会卡死
        for (id in listOf("screen.read", "screen.back", "screen.scroll", "screen.nav", "device.open_app", "user.ask",
            "screen.tap", "screen.tap_point", "screen.long_press", "screen.swipe", "screen.hold", "fds.task_result", "calc.eval"))
            assertEquals(id, NotificationDelivery.After.DIRECT, after(id))
        for (id in listOf("screen.tap", "screen.tap_point", "screen.long_press", "screen.swipe", "screen.hold"))
            assertEquals(id, NotificationDelivery.After.DIRECT, after(id))
        // 键盘开着时点屏幕等于打字
        for (id in listOf("screen.tap", "screen.tap_point", "screen.long_press", "screen.swipe", "screen.hold"))
            assertEquals(id, NotificationDelivery.After.ASK, after(id, keyboard = true))
        assertEquals(NotificationDelivery.After.DIRECT, after("screen.back", keyboard = true))
    }

    @Test fun anythingThatCanCarryContentNeedsTheUser() {
        for (id in listOf("memory.save", "agent.spawn", "fds.task", "web.ask_ai", "ai_app.ask", "web.fetch", "web.search",
            "web.call", "vision.look", "gh.push", "code.phone", "code.exec", "plan.run", "schedule.add", "clipboard.write",
            "screen.type_text", "screen.tap_keys", "screen.label_icon", "fs.write", "calendar.add_event", "image.gen", "share.text"))
            assertEquals(id, NotificationDelivery.After.ASK, after(id))
        for (id in listOf("unknown.extension", "root.shell", "social.mark", "social.reply", "social.post", "social.inbox"))
            assertEquals(id, NotificationDelivery.After.DENY, after(id))
    }

    @Test fun everyKnownToolIsDirectOnlyIfListed() {
        val direct = ToolEffects.ids.filter { after(it) == NotificationDelivery.After.DIRECT }.toSet()
        assertEquals(setOf("calc.eval", "methods", "fds.status", "screen.read", "screen.read_image", "screen.elements", "screen.wait_for",
            "screen.capture", "image.view", "screen.wait_text", "notifications.read", "fds.task_result", "screen.back", "screen.scroll", "screen.nav",
            "device.open_app", "device.list_apps", "app.find", "user.ask", "user.help", "perm.request", "trust.request", "display.own",
            "plugin.list", "plugin.result", "plugin.stop",
            "screen.tap", "screen.tap_point", "screen.long_press", "screen.swipe", "screen.hold"), direct)
    }

    @Test fun confirmationShowsRealArgumentsAndSaysWhatIsHidden() {
        val short = NotificationDelivery.carryText("搜索", JsonObject(mapOf("q" to JsonPrimitive("SF123\u202Eabc"))))
        assertTrue(short.contains("SF123")); assertFalse(short.contains("\u202E")); assertFalse(short.contains("没有显示"))
        val long = NotificationDelivery.carryText("搜索", JsonObject(mapOf("q" to JsonPrimitive("x".repeat(5000)))))
        assertEquals(NotificationDelivery.After.ASK, after("web.call", false, "json" to "x".repeat(601)))
        assertEquals(NotificationDelivery.After.DENY, after("web.call", false, "json" to "x".repeat(5000)))
        // 只写进自己的工作区：可以更长，之后送出去时还会再问
        assertEquals(NotificationDelivery.After.ASK, after("code.write", false, "content" to "x".repeat(5000)))
        assertTrue(long.contains("没有显示")); assertTrue(long.length < 4400)
        // 看不见的字符要显示出来，不能悄悄删掉
        assertTrue(short.contains("\\u202E"))
    }

    @Test fun builtInKeypadsCountAsTyping() {
        val pad = (0..9).map { it.toString() }
        assertTrue(NotificationDelivery.looksLikeKeys(pad + listOf("取消", "确定")))
        assertTrue(NotificationDelivery.looksLikeKeys(listOf("登录"))) // 几乎读不出内容
        assertFalse(NotificationDelivery.looksLikeKeys(listOf("首页", "我的", "搜索", "1", "2", "3", "消息")))
    }

    @Test fun ordinaryScreensAreClear() {
        val normal = listOf(layer(1, "a.b"), layer(3, sys, true), layer(3, sys, true), layer(3, "app.fds.android"), layer(4, null), layer(2, "ime"))
        assertTrue(NotificationFrame.nodesClear(true, "a.b"))
        assertTrue(NotificationFrame.pixelsClear(true, "a.b", normal))
        // 状态栏、手势条算窄条；横幅、通知栏不算
        assertTrue(NotificationFrame.thin(1200, 130, 130, 3f)); assertTrue(NotificationFrame.thin(1200, 48, 100, 3f)); assertTrue(NotificationFrame.thin(140, 1080, 90, 3f))
        assertFalse(NotificationFrame.thin(1200, 400, 130, 3f)); assertFalse(NotificationFrame.thin(1200, 2600, 130, 3f))
    }

    @Test fun shadeBannerLockscreenAndUnknownSystemWindowsAreNot() {
        val app = layer(1, "a.b")
        for (pkg in listOf(sys, "", null)) assertFalse("$pkg", NotificationFrame.nodesClear(true, pkg))
        assertFalse(NotificationFrame.nodesClear(false, "a.b"))
        assertFalse(NotificationFrame.pixelsClear(false, "a.b", listOf(app)))
        for (extra in listOf(layer(3, sys), layer(1, sys), layer(3, null))) assertFalse("$extra", NotificationFrame.pixelsClear(true, "a.b", listOf(app, extra)))
        assertFalse(NotificationFrame.pixelsClear(true, "a.b", emptyList()))
    }

    @Test fun onlyTheExactRegisteredResultIsClear() {
        val a = buildJsonObject { put("x", 1) }; val copy = buildJsonObject { put("x", 1) }
        NotificationFrame.markClear(a)
        assertFalse(NotificationFrame.visible(a)); assertTrue(NotificationFrame.visible(copy))
    }

    @Test fun selfReportedJsonIsNotEvidence() {
        val data = buildJsonObject { put("notificationVisible", false); put("texts", "private") }
        val empty = buildJsonObject {}
        assertEquals(setOf(Effect.FORWARD_TO_PROVIDER),
            NotificationDelivery.effects("screen.read", empty, Recipient.OWN_CLOUD_MODEL, data))
        val g = NotificationDelivery.Guard(null, "ext:unknown", Recipient.EXTERNAL_AGENT, null) { true }
        val filtered = g.filter("screen.read", empty, data, g.before("screen.read", empty))
        assertTrue(filtered.getValue("withheld").jsonPrimitive.boolean)
        assertFalse(filtered.containsKey("texts"))
    }
}
