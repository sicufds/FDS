package app.fds.core.cage

import app.fds.core.cage.CageGate.Verdict.*
import app.fds.core.cage.CageNetworkPolicy.Account
import app.fds.core.cage.CageNetworkPolicy.Level
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CageGateTest {
    private val now = CageClock(3, 1000)
    private val me = "local:a"
    private fun args(vararg a: Pair<String, String>) = JsonObject(a.associate { it.first to JsonPrimitive(it.second) })

    private fun decide(id: String, r: CageRecord, args: JsonObject = JsonObject(emptyMap()), local: Boolean = true, visible: Set<String>? = setOf("a.app"),
                       opens: String? = null, strict: Boolean = false, shared: Boolean = true, granted: Set<Grant> = emptySet(), remembered: Boolean = false,
                       account: Account? = null, legacy: Level = Level.Z, owner: Boolean = false, declined: Set<String> = emptySet(), jsIsolated: Boolean = true): CageGate.Decision {
        val e = ToolEffects.of(id) { (args[it] as? JsonPrimitive)?.contentOrNull.orEmpty() }
        val t = e?.let { CageTarget.of(id, it, args, visible, opens) } ?: Targets()
        val s = Cage.snapshot(me, true, r, legacy, now, owner, true, true, false, false)
        return CageGate.decide(CageGate.Query(id, e, t, local, r, s, now, strict, shared, { it == "home.app" }, granted, remembered, account, declined = declined, jsIsolated = jsIsolated))
    }
    private fun v(id: String, r: CageRecord, vararg a: Pair<String, String>) = decide(id, r, args(*a)).verdict
    private val z = CageRecord(Level.Z, fallback = Level.CHAT)
    private val g = CageRecord(Level.G, lists = Lists(setOf("a.app"), setOf("Download/FDS"), setOf("me/repo"), setOf("ok.com")))
    private val t = CageRecord(Level.T)

    @Test fun zeroTrustRunsBasicsAndAsksForTheRest() {
        for (id in listOf("calc.eval", "code.exec", "web.search", "notifications.read", "code.write", "perm.request")) assertEquals(id, DIRECT, v(id, z))
        for (id in listOf("screen.read", "screen.tap", "device.open_app", "fs.read", "clipboard.read", "gh.push", "code.run")) assertEquals(id, ASK, v(id, z))
        for (id in listOf("shizuku.force_stop", "root.settings_put", "root.shell", "social.mark", "nope")) assertEquals(id, DENY, v(id, z))
        assertEquals(ASK, decide("webtool.create", z, strict = true).verdict)
        // 只问真正需要问的那一类
        assertEquals(setOf(Cls.D2), decide("web.download", z, args("url" to "https://a.com/x", "path" to "Download/x")).asks)
    }

    /** 默认不操作的应用：任何级别都不读屏、不点；打开和其他事情照常；认不出前面是什么时不拦。 */
    @Test fun declinedAppsAreNotOperatedByDefault() {
        val wx = "com.tencent.mm"; val off = setOf(wx)
        val dpm = CageRecord(Level.DPM)
        for ((r, owner) in listOf(z to false, g.copy(lists = Lists(setOf(wx))) to false, t to false, dpm to true)) for (id in listOf("screen.read", "screen.capture", "screen.tap", "screen.type_text", "screen.watch")) {
            val d = decide(id, r, visible = off, owner = owner, declined = off)
            assertEquals("$id ${r.level}", DENY, d.verdict); assertTrue(d.reason, "微信" in d.reason && "全局禁令" in d.reason)
        }
        // 用户点过「本次允许」「以后都允许」也不能越过
        assertEquals(DENY, decide("screen.tap", z, visible = off, granted = setOf(Grant(Cls.B, Kind.APP, wx)), remembered = true, declined = off).verdict)
        // 分屏里有一个就算
        assertEquals(DENY, decide("screen.tap", t, visible = setOf("a.app", wx), declined = off).verdict)
        // 离开、打开、别的应用、认不出来的画面都照常
        for (id in listOf("screen.back", "screen.nav")) assertEquals(id, DIRECT, decide(id, t, visible = off, declined = off).verdict)
        assertEquals(DIRECT, decide("device.open_app", t, args("package" to wx), opens = wx, declined = off).verdict)
        assertEquals(DIRECT, decide("screen.tap", t, declined = off).verdict); assertEquals(DIRECT, decide("screen.tap", t, visible = null, declined = off).verdict)
        assertEquals(DIRECT, decide("code.phone", t, declined = off).verdict)
        // 请别的 AI 应用帮忙要操作它的界面，改用网页版
        val ask = decide("ai_app.ask", t, opens = "com.deepseek.chat", declined = setOf("com.deepseek.chat"))
        assertEquals(DENY, ask.verdict); assertTrue(ask.reason, "web.ask_ai" in ask.reason)
    }

    @Test fun declinedListIsUsable() {
        assertEquals(CageTarget.normal(Kind.APP, "com.tencent.mm"), "com.tencent.mm")
        assertTrue(Declined.apps.size > 90)
        for ((pkg, name) in Declined.apps) { assertEquals(pkg, CageTarget.normal(Kind.APP, pkg)); assertTrue(pkg, name.isNotBlank() && ' ' !in name)
            // 固定禁止的不重复列；输入法会出现在所有应用里，不能收
            assertFalse(pkg, app.fds.tools.screen.ScreenPrivacy.isMoneyApp(pkg)); assertFalse(pkg, "sogou" in pkg || "inputmethod" in pkg || "ime" == pkg.substringAfterLast('.')) }
        for (own in listOf("app.fds.android", "com.openai.chatgpt", "com.anthropic.claude")) assertFalse(own, own in Declined.apps)
    }

    @Test fun generalTrustUsesLists() {
        assertEquals(DIRECT, v("screen.tap", g)); assertEquals(ASK, decide("screen.tap", g, visible = setOf("a.app", "b.app")).verdict)
        assertEquals(DIRECT, decide("screen.tap", g, visible = setOf("home.app")).verdict); assertEquals(ASK, decide("screen.tap", g, visible = null).verdict)
        assertEquals(DIRECT, v("fs.read", g, "path" to "/storage/emulated/0/Download/FDS/a.txt"))
        for (p in listOf("Download/a.txt", "Download/FDS2/a", "Download/FDS/../a", "/data/a", "")) assertEquals(p, ASK, v("fs.read", g, "path" to p))
        assertEquals(ASK, v("fs.copy", g, "from" to "Download/FDS/a", "to" to "Pictures/a"))
        assertEquals(DIRECT, v("gh.push", g, "repo" to "Me/Repo")); assertEquals(ASK, v("gh.push", g, "repo" to "me/other"))
        assertEquals(DIRECT, v("web.call", g, "url" to "https://api.ok.com/x", "json" to "{}")); assertEquals(ASK, v("web.call", g, "url" to "https://notok.com/", "json" to "{}"))
        assertEquals(DIRECT, v("device.open_app", g, "package" to "any.app")); assertEquals(ASK, v("clipboard.read", g)); assertEquals(ASK, v("shizuku.force_stop", g))
    }

    @Test fun fullTrustStillAsksForDeletionAndNeedsSpecialGrants() {
        for (id in listOf("screen.tap", "clipboard.read", "shizuku.list_packages", "code.phone")) assertEquals(id, DIRECT, v(id, t))
        assertEquals(DIRECT, v("fs.write", t, "path" to "DCIM/a"))
        for (id in app.fds.relay.Remember.ONCE - setOf("root.shell", "social.mark")) {
            assertEquals(id, ASK, v(id, t)); assertEquals(id, ASK, decide(id, t, remembered = true).verdict); assertTrue(id, decide(id, t).grants.isEmpty()) }
        assertEquals(ASK, v("gh.push", t, "repo" to "sicufds/fds-releases")); assertEquals(DIRECT, v("gh.push", t, "repo" to "me/x"))
        val acc = Account(me, "social", "qq#1")
        assertEquals(DENY, v("social.reply", t)); assertEquals(DENY, decide("social.reply", t, account = acc).verdict)
        assertEquals(DENY, decide("social.reply", t.copy(e4 = setOf("social" to "qq#1")), account = acc).verdict)
        assertEquals(DIRECT, decide("social.reply", t.copy(e3 = true, e4 = setOf("social" to "qq#1")), account = acc).verdict)
        assertEquals(DENY, decide("social.reply", g.copy(e3 = true, e4 = setOf("social" to "qq#1")), account = acc).verdict)
    }

    /** 专用设备上系统命令不逐次问；其他必须确认的、禁令、退出专用设备之后都不变。 */
    @Test fun dedicatedDeviceRunsSystemCommandsWithoutAsking() {
        val d = CageRecord(Level.DPM, fallback = Level.G); val off = args("command" to "pm disable-user --user 0 a.b")
        for (id in listOf("root.settings_put", "root.debloat", "root.restore_app", "shizuku.force_stop", "shizuku.set_radio")) assertEquals(id, DIRECT, decide(id, d, args("package" to "a.b"), owner = true).verdict)
        assertEquals(DIRECT, decide("system.run", d, off, owner = true).verdict); assertEquals(ASK, decide("system.run", t, off).verdict); assertEquals(DIRECT, decide("system.look", t, args("command" to "dumpsys battery")).verdict)
        assertEquals("不是专用设备就按回落的级别", ASK, decide("system.run", d, off).verdict)
        for (id in listOf("fs.delete", "sms.compose", "phone.dial")) assertEquals(id, ASK, decide(id, d, args("path" to "Download/a", "package" to "a.b"), owner = true).verdict)
        assertEquals(DENY, decide("system.run", d.copy(bans = setOf(Ban("ALL", Kind.APP, "a.b"))), off, owner = true).verdict)
        assertEquals(DENY, decide("system.run", d.copy(bans = setOf(Ban("ALL", Kind.APP, "a.b"))), args("command" to "认不出来"), owner = true).verdict)
    }

    @Test fun bansBeatEveryLevelAndNeverPrompt() {
        val app = Ban("ALL", Kind.APP, "b.app")
        for (r in listOf(z, g, t, CageRecord(Level.DPM))) {
            val b = r.copy(bans = setOf(app))
            fun x(id: String, vis: Set<String>?, vararg a: Pair<String, String>) = decide(id, b, args(*a), visible = vis, owner = true, remembered = true).verdict
            assertEquals(DENY, x("screen.tap", setOf("b.app"))); assertEquals(DENY, x("screen.read", setOf("a.app", "b.app")))
            assertEquals(DENY, x("screen.tap", null)); assertEquals(DENY, x("device.open_app", setOf("a.app"), "package" to "B.App"))
            assertEquals(DENY, x("device.open_url", setOf("a.app"), "url" to "https://a.com")); assertEquals(DENY, x("share.text", setOf("a.app"), "text" to "x"))
            assertEquals(DENY, x("shizuku.force_stop", setOf("a.app"), "package" to "b.app"))
            assertEquals(DENY, decide("device.apk_resources", b, args("package" to "B.App"),
                opens = "a.app", visible = setOf("a.app"), owner = true, remembered = true).verdict)
            assertEquals(DENY, x("device.apk_resources", setOf("a.app")))
            assertNotEquals(DENY, x("screen.back", setOf("b.app"))); assertNotEquals(DENY, x("screen.tap", setOf("a.app"))); assertNotEquals(DENY, x("calc.eval", null))
        }
        assertEquals(DENY, v("shizuku.force_stop", t.copy(bans = setOf(Ban("C2", null, ""))), "package" to "a.b"))
        assertEquals(DENY, v("web.search", t.copy(bans = setOf(Ban("E", null, "")))))
        val f = t.copy(bans = setOf(Ban("D", Kind.FOLDER, "DCIM/Camera")))
        for (p in listOf("DCIM/Camera/a.jpg", "dcim/camera", "DCIM", "../DCIM")) assertEquals(p, DENY, v("fs.copy", f, "from" to p, "to" to "x/y"))
        assertEquals(DIRECT, v("fs.list", f, "path" to "DCIM")); assertEquals(DENY, v("fs.search", f, "query" to "a"))
        assertEquals(DENY, v("web.fetch", t.copy(bans = setOf(Ban("ALL", Kind.SITE, "bad.com"))), "url" to "https://x.bad.com/"))
        assertEquals(DIRECT, v("web.search", t.copy(bans = setOf(Ban("ALL", Kind.SITE, "bad.com")))))
    }

    @Test fun switchesDenyWithoutAsking() {
        for (r in listOf(z, g, t)) {
            assertEquals(DENY, v("web.search", r.copy(network = false))); assertEquals(DENY, v("gh.push", r.copy(network = false)))
            assertEquals(DENY, v("notifications.read", r.copy(readNotifications = false))); assertEquals(DENY, v("calc.eval", r.copy(suspended = true)))
            assertEquals(DIRECT, v("calc.eval", r.copy(network = false, readNotifications = false)))
        }
        assertEquals(DENY, decide("calc.eval", CageRecord(), legacy = Level.CHAT).verdict)
        val s = Cage.snapshot(me, true, null, Level.G, now, false, true, true, false, false)
        assertEquals(DENY, CageGate.decide(CageGate.Query("calc.eval", ToolEffects.of("calc.eval") { "" }, Targets(), true, null, s, now)).verdict)
    }

    @Test fun externalAgentsCannotBorrowTheLocalRole() {
        for (id in listOf("fds.task", "schedule.add", "memory.recall", "code.run", "code.exec", "code.read", "schedule.list", "notes.read")) {
            assertEquals(id, ASK, decide(id, z, local = false).verdict)
        }
        for (id in listOf("calc.eval", "web.search", "notifications.read", "methods")) assertEquals(id, DIRECT, decide(id, z, local = false).verdict)
        assertEquals(DIRECT, decide("code.read", z, local = false, shared = false).verdict)
        // JavaScript 和 Lua 在隔离进程里，只能计算；手机没有 JavaScript 隔离环境时照旧先问
        for (id in listOf("code.js", "code.lua")) assertEquals(id, DIRECT, decide(id, z, local = false).verdict)
        for (r in listOf(z, g)) assertEquals(ASK, decide("code.js", r, local = false, jsIsolated = false).verdict)
        assertEquals(DENY, decide("code.js", CageRecord(Level.CHAT), local = false).verdict)
        assertEquals(ASK, decide("fds.task", g, local = false).verdict); assertEquals(DIRECT, decide("fds.task", t, local = false).verdict)
        assertEquals(DENY, decide("fds.task", t.copy(bans = setOf(Ban("ALL", Kind.APP, "x.y"))), local = false).verdict)
    }

    /** 换算在读取记录时完成；真有没级别的记录走到这里，一律拒绝，不回到旧规则。 */
    @Test fun recordWithoutALevelIsRefused() { for (id in ToolEffects.ids) assertEquals(id, DENY, decide(id, CageRecord()).verdict) }

    @Test fun zeroTrustHardLimits() {
        val r = z
        for (id in listOf("root.shell", "social.reply", "social.mark")) assertEquals(id, DENY, v(id, r))
        for (id in listOf("web.search", "calc.eval", "notifications.read")) assertEquals(id, DIRECT, v(id, r))
        assertEquals(DENY, v("screen.tap", r.copy(bans = setOf(Ban("B", null, "")))))
    }

    @Test fun taskGrantCoversSameClassAndObjectOnly() {
        val d = decide("screen.tap", z); assertEquals(setOf(Grant(Cls.B, Kind.APP, "a.app")), d.grants)
        assertEquals(DIRECT, decide("screen.type_text", z, granted = d.grants).verdict); assertEquals(DIRECT, decide("screen.back", z, granted = d.grants).verdict)
        assertEquals(ASK, decide("screen.tap", z, visible = setOf("b.app"), granted = d.grants).verdict); assertEquals(ASK, decide("fs.read", z, args("path" to "a/b.txt"), granted = d.grants).verdict)
        val f = decide("fs.read", z, args("path" to "Docs/x/a.txt")).grants; assertEquals(setOf(Grant(Cls.D2, Kind.FOLDER, "Docs/x")), f)
        assertEquals(DIRECT, decide("fs.write", z, args("path" to "Docs/x/b.txt"), granted = f).verdict); assertEquals(ASK, decide("fs.write", z, args("path" to "Docs/b.txt"), granted = f).verdict)
        // 基础类只记这个工具，不扩大到整类
        val m = decide("memory.recall", z, local = false).grants; assertEquals(ASK, decide("fds.task", z, local = false, granted = m).verdict)
        assertTrue(decide("screen.tap", z, visible = null).grants.isEmpty())
        // 禁令仍然优先
        assertEquals(DENY, decide("screen.tap", z.copy(bans = setOf(Ban("B", Kind.APP, "a.app"))), granted = d.grants).verdict)
    }

    @Test fun temporaryScopeEndsOnTimeOrReboot() {
        val lists = Lists(apps = setOf("a.app"), repos = setOf("me/repo"))
        for (base in listOf(z)) {
            assertEquals(DIRECT, v("screen.tap", base.copy(temp = Temp(3, 1001, lists)))); assertEquals(DIRECT, v("gh.push", base.copy(temp = Temp(3, 1001, lists)), "repo" to "me/repo"))
            for (dead in listOf(Temp(3, 1000, lists), Temp(2, 9999, lists))) assertNotEquals(DIRECT, v("screen.tap", base.copy(temp = dead)))
            assertNotEquals(DIRECT, v("shizuku.force_stop", base.copy(temp = Temp(3, 1001, lists)), "package" to "a.app"))
            assertNotEquals(DIRECT, v("fs.delete", base.copy(temp = Temp(3, 1001, Lists(folders = setOf("a")))), "path" to "a/b"))
        }
    }

    @Test fun recordRoundTripAndOldVersion() {
        val r = g.copy(bans = setOf(Ban("ALL", Kind.APP, "b.app"), Ban("C2", null, "")), temp = Temp(3, 50, Lists(sites = setOf("a.com"))))
        assertEquals(r, Cage.decode(Cage.encode(r)))
        val v1 = JsonObject(Cage.encode(t) - "lists" - "bans" - "temp" + ("v" to JsonPrimitive(1))); assertEquals(t, Cage.decode(v1))
        assertNull(Cage.decode(JsonObject(Cage.encode(t) - "bans")))
        assertFalse(r.copy(bans = setOf(Ban("ALL", null, ""))).valid); assertFalse(r.copy(lists = Lists(apps = setOf("not a package"))).valid)
        fun w(a: CageRecord, b: CageRecord) = Cage.widens(a, b, Level.Z, now, false)
        assertTrue(w(r, r.copy(bans = emptySet()))); assertTrue(Cage.needsIdentity(r, r.copy(bans = emptySet()))); assertFalse(w(r.copy(bans = emptySet()), r))
        assertTrue(w(g, g.copy(lists = g.lists.copy(apps = setOf("a.app", "c.app"))))); assertFalse(w(g, g.copy(lists = Lists())))
    }

    @Test fun tighteningNeverCountsAsWidening() {
        fun w(a: CageRecord, b: CageRecord) = Cage.widens(a, b, Level.Z, now, false)
        for (from in listOf(z, g, t)) for (f in listOf(Level.CHAT, Level.Z)) assertFalse("$from", w(from, CageRecord(Level.CHAT, fallback = f)))
        assertFalse(w(t, g.copy(lists = Lists()))); assertFalse(w(g, z)); assertFalse(w(t, t.copy(suspended = true)))
        // 限时级别的回落变高仍算放宽
        val timed = CageRecord(Level.T, 3, 5000, Level.CHAT); assertTrue(w(timed, timed.copy(fallback = Level.G)))
        assertTrue(w(CageRecord(Level.CHAT), z)); assertTrue(w(z, g)); assertTrue(w(g, t))
    }

    @Test fun temporaryAndRememberedGrantsNeverOverrideTheBoundary() {
        val temp = Temp(3, 5000, Lists(apps = setOf("a.app")))
        assertFalse(temp.live(CageClock(3, -1)))
        assertFalse(CageGate.acceptsTemp(t.copy(bans = setOf(Ban("D", Kind.FOLDER, "Docs/private"))),
            Lists(folders = setOf("Docs"))))
        assertTrue(CageGate.acceptsTemp(t, temp.lists))
        assertFalse(CageGate.acceptsTemp(t.copy(suspended = true), temp.lists))
        assertEquals(ASK, decide("fds.task", g.copy(temp = temp), local = false, remembered = true).verdict)
        assertEquals(DENY, decide("fds.task", t.copy(network = false), local = false, remembered = true).verdict)
        assertEquals(DENY, decide("code.phone", t.copy(network = false)).verdict)
        assertEquals(DENY, decide("code.phone", t.copy(readNotifications = false)).verdict)
        assertEquals(DENY, v("web.search", t.copy(bans = setOf(Ban("ALL", Kind.SITE, "bing.com")))))
        assertTrue(decide("web.call", z, args("json" to "{}")).grants.isEmpty())
        assertTrue(decide("gh.push", t, args("repo" to "fds-releases")).grants.isEmpty())
        assertEquals(ASK, v("gh.push", t, "repo" to "fds-releases"))
        assertEquals(DENY, decide("device.open_url", t.copy(bans = setOf(Ban("ALL", Kind.APP, "b.app"))),
            args("package" to "a.app", "url" to "https://a.com"), opens = "b.app").verdict)
    }

    @Test fun redirectsStayEncryptedAndAnonymous() {
        val start = java.net.URL("https://a.example/path")
        fun ok(next: String, from: java.net.URL = start) = CageTarget.hop(from, java.net.URL(from, next))
        for (next in listOf("/more", "https://www.a.example/", "https://cdn.other.example/file")) assertTrue(next, ok(next))
        for (next in listOf("http://a.example", "https://user@other.example", "ftp://a.example/x")) assertFalse(next, ok(next))
        assertTrue(ok("https://a.example/", java.net.URL("http://a.example/")))
    }

    @Test fun rememberedIsHonouredExactlyWhenOffered() {
        // 用户明确勾过的必须生效；不能兑现的不提供这个选项
        for (r in listOf(z, g)) for (id in app.fds.relay.Remember.TOOL + "web.call") {
            val a = if (id == "web.call") args("url" to "https://x.com/", "json" to "{}") else args("path" to "Docs/a/b.txt", "repo" to "me/other", "package" to "q.app")
            val first = decide(id, r, a, local = false, strict = true, visible = setOf("q.app"))
            if (first.verdict != ASK) continue
            assertEquals(id, first.rememberable, decide(id, r, a, local = false, strict = true, visible = setOf("q.app"), remembered = true).verdict == DIRECT)
        }
        assertTrue(decide("screen.tap", z, local = false, strict = true).rememberable); assertFalse(decide("fds.task", z, local = false).rememberable)
        assertFalse(decide("fs.delete", t, args("path" to "a/b")).rememberable)
    }

    @Test fun simpleToolsOfferATaskChoiceButOpaqueOnesDoNot() {
        for (id in listOf("flashlight.set", "timer.set", "settings.set_volume", "screen.back", "vision.look")) assertTrue(id, decide(id, z, args("path" to "files/a.png")).grants.isNotEmpty())
        for (id in listOf("plan.run", "code.phone", "web.ask_ai", "share.text")) assertTrue(id, decide(id, z).grants.isEmpty())
        val f = decide("flashlight.set", z).grants; assertEquals(ASK, decide("timer.set", z, granted = f).verdict)
    }

    @Test fun recheckAllowsNarrowerButNeverWider() {
        fun d(v: CageGate.Verdict, apps: Set<String>, asks: Set<Cls> = setOf(Cls.B), l: Level = Level.Z, gen: Long = 1) = CageGate.Decision(v, asks = asks, apps = apps, level = l, generation = gen)
        val asked = d(ASK, setOf("a", "home"))
        assertTrue(asked.stillCovers(d(ASK, setOf("a")))); assertTrue(asked.stillCovers(d(DIRECT, setOf("a"), emptySet())))
        assertFalse(asked.stillCovers(d(ASK, setOf("a", "b")))); assertFalse(asked.stillCovers(d(ASK, setOf("a"), setOf(Cls.B, Cls.D2))))
        assertFalse(asked.stillCovers(d(DENY, setOf("a")))); assertFalse(asked.stillCovers(d(ASK, setOf("a"), l = Level.G))); assertFalse(asked.stillCovers(d(ASK, setOf("a"), gen = 2)))
        val direct = d(DIRECT, setOf("a"), emptySet()); assertTrue(direct.stillCovers(d(DIRECT, setOf("b"), emptySet()))); assertFalse(direct.stillCovers(d(ASK, setOf("a"))))
        assertEquals("同意时显示的是A、HOME，现在是B", asked.difference(d(ASK, setOf("b"))) { it.uppercase() })
        assertTrue(asked.difference(d(ASK, setOf("a"), gen = 2)) { it }.contains("改动"))
    }

    @Test fun everyToolHasADecisionAtEveryLevel() {
        for (id in ToolEffects.ids) for (r in listOf(z, g, t)) { val d = decide(id, r); if (d.verdict == DENY) assertTrue(id, d.reason.isNotBlank()) }
        // 级别升高不会变严
        val rank = listOf(DIRECT, ASK, DENY)
        for (id in ToolEffects.ids) listOf(z, g, t).map { rank.indexOf(decide(id, it).verdict) }.zipWithNext { a, b -> assertTrue(id, b <= a) }
    }
}
