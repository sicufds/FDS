package app.fds.core.cage

import app.fds.AccessRequest
import app.fds.core.cage.CageGate.Verdict.*
import app.fds.core.cage.CageNetworkPolicy.Level
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AccessAskTest {
    private val now = CageClock(3, 1000)
    private val some = Lists(apps = setOf("a.app"), folders = setOf("Download/x"), repos = setOf("me/repo"), sites = setOf("ok.com"))
    private val z = CageRecord(Level.Z, fallback = Level.CHAT)
    private val g = CageRecord(Level.G, lists = Lists(apps = setOf("old.app")))
    private fun ask(l: Level?, lists: Lists = some, h: Int? = 24) = AccessAsk(l, lists, h)

    @Test fun declinedAppsCannotBeRequested() {
        val r = CageRecord(Level.Z, fallback = Level.CHAT); val wx = "com.tencent.mm"
        for (level in listOf(null, Level.G)) {
            val ask = AccessAsk(level, Lists(apps = setOf("a.app", wx)))
            assertNull(ask.problem(r, Level.Z, false)); assertTrue(ask.problem(r, Level.Z, false, setOf(wx))!!.contains("微信"))
            assertNull(AccessAsk(level, Lists(apps = setOf("a.app"))).problem(r, Level.Z, false, setOf(wx)))
        }
    }

    @Test fun whatCannotBeRequestedNeverReachesThePopup() {
        assertNull(ask(null).problem(z, Level.Z, false)); assertNull(ask(Level.G).problem(z, Level.Z, false)); assertNull(ask(Level.T).problem(g, Level.G, false))
        for (l in listOf(Level.DPM, Level.Z, Level.CHAT)) assertNotNull("$l", ask(l).problem(g, Level.G, false))
        for (h in listOf(-1, 169)) assertNotNull(ask(Level.G, h = h).problem(z, Level.Z, false)); assertNull(ask(Level.G, h = null).problem(z, Level.Z, false))
        assertNotNull(ask(Level.T, Lists()).problem(z, Level.Z, false))
        assertNotNull(ask(null).problem(z, Level.CHAT, false)); assertNotNull(ask(null).problem(z, Level.Z, true)); assertNotNull(ask(null).problem(z.copy(suspended = true), Level.Z, false))
        for (b in listOf(Ban("ALL", Kind.APP, "a.app"), Ban("D2", null, ""), Ban("E2", Kind.SITE, "ok.com")))
            for (l in listOf(null, Level.G, Level.T)) assertNotNull("$b $l", ask(l).problem(z.copy(bans = setOf(b)), Level.Z, false))
        assertNotNull(ask(Level.G, Lists(apps = setOf("old.app"))).problem(g, Level.G, false))
    }

    @Test fun raisingKeepsBansAndFallsBackToWhatTheUserHadForGood() {
        val bans = setOf(Ban("ALL", Kind.APP, "b.app"))
        val a = ask(Level.G).next(z.copy(bans = bans), Level.Z, false)
        assertEquals(Level.G, a.level); assertEquals(Level.Z, a.fallback); assertEquals(some, a.lists); assertEquals(bans, a.bans); assertTrue(a.valid)
        val b = ask(Level.T).next(g, Level.G, false)
        assertEquals(Level.T, b.level); assertEquals(Level.G, b.fallback); assertEquals(g.lists, b.lists); assertTrue(b.valid)
        // 限时的 G 不能借申请 T 变成长期的 G
        val limited = g.copy(boot = 3, deadline = 5000)
        ask(Level.T).next(limited, Level.G, true).let { assertEquals(Level.Z, it.fallback); assertNull(it.deadline); assertTrue(it.valid) }
        // 只加名单：级别和截止时间都不动
        ask(Level.G).next(limited, Level.G, true).let { assertEquals(limited.copy(lists = limited.lists + some), it) }
        // 比现在低的级别不会降级
        assertEquals(CageRecord(Level.T), ask(Level.G).next(CageRecord(Level.T), Level.T, false))
        // 已到期回落到 Z 的记录：重新申请后仍以 Z 为回落
        ask(Level.G).next(CageRecord(Level.T, 3, 10, Level.Z), Level.Z, true).let { assertEquals(Level.G, it.level); assertEquals(Level.Z, it.fallback); assertTrue(it.valid) }
        // 不带其他放宽
        for (n in listOf(a, b)) { assertFalse(n.e3); assertTrue(n.e3Providers.isEmpty() && n.e4.isEmpty()); assertNull(n.temp) }
        assertTrue(Cage.widens(z, a, Level.Z, now, false)); assertTrue(Cage.needsIdentity(g, b)); assertFalse(Cage.needsIdentity(z, ask(Level.G).next(z, Level.Z, false)))
    }

    private fun decide(id: String, r: CageRecord, granted: Set<Grant>, visible: Set<String> = setOf("a.app"), local: Boolean = true, vararg a: Pair<String, String>): CageGate.Verdict {
        val args = JsonObject(a.associate { it.first to JsonPrimitive(it.second) })
        val e = ToolEffects.of(id) { (args[it] as? JsonPrimitive)?.contentOrNull.orEmpty() }!!
        val s = Cage.snapshot("local:a", true, r, Level.Z, now, false, true, true, false, false)
        return CageGate.decide(CageGate.Query(id, e, CageTarget.of(id, e, args, visible, null), local, r, s, now, granted = granted)).verdict
    }

    @Test fun taskOnlyGrantCoversTheListAndNothingElse() {
        val mine = ask(Level.T).taskGrants()
        for (r in listOf(z, g)) {
            val n = r.level!!.name
            assertEquals(n, DIRECT, decide("screen.tap", r, mine))
            assertEquals(n, DIRECT, decide("fs.write", r, mine, a = arrayOf("path" to "Download/x/a.txt")))
            assertEquals(n, DIRECT, decide("gh.push", r, mine, a = arrayOf("repo" to "me/repo")))
            assertNotEquals(n, DIRECT, decide("screen.tap", r, mine, visible = setOf("a.app", "b.app")))
            assertNotEquals(n, DIRECT, decide("fs.write", r, mine, a = arrayOf("path" to "Download/y/a.txt")))
            assertNotEquals(n, DIRECT, decide("gh.push", r, mine, a = arrayOf("repo" to "me/other")))
            // 删除、个人信息、系统命令不在内
            assertNotEquals(n, DIRECT, decide("fs.delete", r, mine, a = arrayOf("path" to "Download/x/a.txt")))
            assertNotEquals(n, DIRECT, decide("clipboard.read", r, mine)); assertNotEquals(n, DIRECT, decide("shizuku.force_stop", r, mine, a = arrayOf("package" to "a.app")))
            assertNotEquals(n, DIRECT, decide("screen.tap", r, emptySet()))
            assertEquals(n, DENY, decide("screen.tap", r.copy(bans = setOf(Ban("ALL", Kind.APP, "a.app"))), mine))
        }
        assertEquals(ASK, decide("fds.task", z, mine, local = false))
    }

    @Test fun addingToTheListNeverTurnsTimedTrustIntoPermanent() {
        val plan = ask(Level.G).next(g, Level.G, limited = true)
        assertEquals(60_000L, ask(Level.G).timed(plan, false, now, 60_000L).deadline); assertEquals(now.boot, ask(Level.G).timed(plan, false, now, 60_000L).boot)
        // 还剩 1 秒时申请，2 秒后才确认：截止点不变，按已到期处理，不会变成长期
        val late = ask(Level.G).timed(plan, false, CageClock(3, 4000), 3000L)
        assertEquals(3000L, late.deadline); assertTrue(late.valid); assertTrue(Cage.expired(late, CageClock(3, 4000)))
        assertEquals(plan, ask(Level.G).timed(plan, false, now, null))
        assertEquals(now.elapsed + 24 * 3600_000L, ask(Level.T).timed(plan, true, now, 60_000L).deadline)
    }

    @Test fun addingToTheListNeverRevivesAnExpiredLevel() {
        // T 级限时已到期，回落到 G；只申请加名单
        val expired = CageRecord(Level.T, 3, 500, Level.G, lists = Lists(apps = setOf("old.app")))
        assertEquals(Level.G, Cage.effective(expired, Level.Z, now, false))
        val a = ask(Level.G); assertFalse(a.raises(Level.G)); assertNull(a.problem(expired, Level.G, false))
        val plan = a.timed(a.next(expired, Level.G, limited = true), a.raises(Level.G), now, null)
        assertEquals(Level.G, plan.level); assertNull(plan.deadline); assertEquals(Level.Z, plan.fallback); assertTrue(plan.valid)
        assertEquals(expired.lists + some, plan.lists); assertFalse(Cage.needsIdentity(expired, plan))
        assertEquals(Level.G, Cage.effective(plan, Level.Z, now, false))
        // 名单里已经有的，不再弹窗
        assertNotNull(ask(Level.G, Lists(apps = setOf("old.app"))).problem(expired, Level.G, false))
        // 到期后回落到 Z，再申请 G：算升级，有新的时限
        assertTrue(a.raises(Level.Z)); assertEquals(now.elapsed + 24 * 3600_000L, a.timed(a.next(expired.copy(fallback = Level.Z), Level.Z, true), true, now, null).deadline)
        // 真要升回 T，仍要身份验证
        assertTrue(Cage.needsIdentity(expired, ask(Level.T).next(expired, Level.G, true)))
    }

    private fun parse(s: String) = AccessRequest.parse(Json.parseToJsonElement(s).jsonObject)
    @Test fun oneBadItemRejectsTheWholeRequest() {
        val ok = parse("""{"apps":["a.app"],"folders":["/sdcard/Download/x/"],"repos":["Me/Repo"],"level":"g","reason":"r"}""").first!!
        assertEquals(Level.G, ok.level); assertEquals(24, ok.hours); assertEquals(setOf("Download/x"), ok.lists.folders); assertEquals(setOf("me/repo"), ok.lists.repos)
        assertNull(parse("""{"apps":["a.app"]}""").first!!.level); assertNull(parse("""{"apps":["a.app"],"level":"T","hours":0}""").first!!.hours)
        for (bad in listOf("""{"apps":["a.app","x"]}""", """{"folders":["../x"]}""", """{"folders":["/data/x"]}""", """{"folders":["/sdcard"]}""", """{"apps":"a.app"}""", """{"apps":[["a.app"]]}""",
            """{"apps":["app.fds.android"]}""", """{"apps":["com.android.settings"]}""", """{"apps":["com.eg.android.AlipayGphone"]}""", """{"apps":["a.app"],"level":"X"}"""))
            assertNull(bad, parse(bad).first)
    }
}
