package app.fds.core.cage

import app.fds.core.cage.CageGate.Verdict
import app.fds.core.cage.CageGate.Verdict.*
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.tool.Capability
import app.fds.core.tool.Target
import app.fds.core.tool.ToolBook
import app.fds.tools.files.PhonePaths
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 旧开关换算成新设置之后，任何组合都不比原来宽。只比较判断结果，不执行操作。 */
class LimitsTest {
    @get:Rule val dir = TemporaryFolder()
    private val now = CageClock(3, 1000)

    /** 旧规则里每个工具要开哪些开关，直接从源码读，新增工具自动跟上。 */
    private val needs: Map<String, Set<Capability>> by lazy {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        val m = HashMap<String, Set<Capability>>()
        for (f in root.walk().filter { it.extension == "kt" }) {
            val s = f.readText()
            for (d in Regex("(?:ToolDescriptor|quickDescriptor|desc)\\(\\s*(?:id = )?\"([a-z_]+\\.[a-z_]+)\"").findAll(s)) {
                val end = Regex("\\n    override |\\n    \\)\\n").find(s, d.range.last)?.range?.first ?: s.length
                val part = s.substring(d.range.first, end)
                m[d.groupValues[1]] = Capability.values().filter { Regex("(requiredCapabilities = setOf\\([^)]*|capability = )[^)\\n]*Capability\\.${it.name}\\b|Capability\\.${it.name}\\b").containsMatchIn(part) }.toSet() - Capability.LAUNCH_APPS
            }
        }
        for (id in ToolBook.ids.filter { it.startsWith("root.") } + "system.run" + "system.look") m[id] = setOf(Capability.SHIZUKU)
        m
    }
    private val key = mapOf(Capability.ACCESSIBILITY_SERVICE to "allow_read", Capability.ACCESSIBILITY_TOUCH to "allow_touch", Capability.ACCESSIBILITY_INPUT to "allow_type", Capability.SCREEN_IMAGE to "allow_ocr",
        Capability.SYSTEM_SETTINGS to "allow_settings", Capability.CLIPBOARD to "allow_clipboard", Capability.NOTIFICATIONS to "allow_notif", Capability.SHIZUKU to "allow_shizuku")

    @Test fun capabilitiesAreFound() {
        for ((id, c) in listOf("screen.read" to Capability.ACCESSIBILITY_SERVICE, "screen.tap" to Capability.ACCESSIBILITY_TOUCH, "screen.nav" to Capability.ACCESSIBILITY_TOUCH, "screen.type_text" to Capability.ACCESSIBILITY_INPUT, "screen.capture" to Capability.SCREEN_IMAGE,
            "clipboard.read" to Capability.CLIPBOARD, "notifications.read" to Capability.NOTIFICATIONS, "settings.set_volume" to Capability.SYSTEM_SETTINGS, "shizuku.force_stop" to Capability.SHIZUKU, "screen.wait_text" to Capability.ACCESSIBILITY_SERVICE))
            assertEquals(id, setOf(c), needs[id])
        assertEquals(emptySet<Capability>(), needs["calc.eval"])
    }

    private fun args(vararg a: Pair<String, String>) = JsonObject(a.associate { it.first to JsonPrimitive(it.second) })
    private val samples = listOf(args(), args("path" to "Download/a.txt"), args("path" to "Download"), args("path" to "/sdcard/Download/x/b.txt"), args("path" to "Pictures/a.png"), args("path" to "download/a"), args("path" to ""), args("path" to "/"),
        args("path" to "Download/../Pictures/a"), args("path" to " My/a"), args("path" to "My/a"), args("from" to "Download/a", "to" to "Pictures/a"), args("path" to "files/a.npk", "out" to "Pictures/b"), args("path" to "files/a.png"), args("package" to "com.a.b", "path" to "x"),
        args("url" to "https://a.com/x", "path" to "Pictures/x"), args("url" to "https://a.com", "upload" to "files/a"), args("action" to "notifications"), args("action" to "open"), args("command" to "am force-stop com.a.b"))

    /** 旧规则：先过权限判断，再过开关，最后由文件工具核对文件夹。 */
    private fun old(id: String, cage: Verdict, on: (String) -> Boolean?, remote: Boolean, files: String, a: JsonObject, e: ToolEffect): Verdict {
        if (cage == DENY) return DENY
        for (c in needs[id].orEmpty()) { val k = key[c] ?: continue; if (!(remote && k in setOf("allow_read", "allow_touch", "allow_type")) && on(k) != true) return DENY }
        return files(id, cage, files, setOf("Download", " My"), a, e)
    }

    /** 文件工具动手前自己的核对，新旧都有；新的按这个智能体的范围核对。 */
    private fun files(id: String, v: Verdict, mode: String, folders: Set<String>, a: JsonObject, e: ToolEffect): Verdict {
        val t = ToolBook[id]!!.target
        if (v == DENY || Cls.D2 !in e.classes) return v
        if (t.app == Target.App.DATA_FOLDER) return if (mode == "off") DENY else v
        // 下载固定存进「下载/FDS」，不经过文件工具
        if (t.folder == Target.Folder.NONE || id == "web.download" || id == "browser.download") return v
        val mixed = t.folder == Target.Folder.PHONE_SIDE || id in setOf("file.inspect", "image.view", "image.edit", "vision.look", "vision.detect")
        // Python 任务只看它登记的手机文件，没有 path 这类参数
        val paths = if (t.folder == Target.Folder.PYTHON) app.fds.core.pytask.PyTasks.phoneSources(id, a) else listOf("path", "from", "to", "out").mapNotNull { (a[it] as? JsonPrimitive)?.content }
        val phone = paths.filterNot { mixed && app.fds.tools.game.Game.inWorkspace(it) }
        if (phone.isEmpty() && paths.isNotEmpty()) return v
        if (mode == "off") return DENY
        for (p in phone) if (p.isNotBlank()) try { PhonePaths.resolve(dir.root, p, mode, folders, id in setOf("fs.list", "fs.search")) } catch (_: Exception) { return DENY }
        return v
    }

    @Test fun convertedIsNeverWider() {
        for (f in listOf("Download", "Pictures", " My", "My")) dir.newFolder(f)
        val rank = listOf(DIRECT, ASK, DENY); val stricter = sortedMapOf<String, MutableSet<String>>(); var compared = 0
        val levels = listOf(CageRecord(Level.Z, fallback = Level.CHAT), CageRecord(Level.G, lists = Lists(setOf("a.app"), setOf("Download", "Pictures"))), CageRecord(Level.T), CageRecord(Level.DPM), CageRecord(Level.CHAT, fallback = Level.CHAT))
        for (id in ToolBook.ids) {
            // 这个工具用得到的开关全部组合：开、关、从没设置过
            val used = (needs[id].orEmpty().mapNotNull { key[it] } + ToolBook[id]!!.effect.let { e -> listOfNotNull("allow_web".takeIf { e.network.any { it != CageNetworkPolicy.Effect.READ_NOTIFICATION } || id == "device.open_link" },
                "allow_notif".takeIf { Cls.P1 in e.classes || id == "screen.nav" }, "allow_shizuku".takeIf { Cls.C2 in e.classes }) }).distinct() + (if (id == "screen.watch") listOf("allow_read") else emptyList())
            var combos = listOf(emptyMap<String, Boolean?>())
            for (k in used) combos = combos.flatMap { c -> listOf(true, false, null).map { c + (k to it) } }
            for (c in combos) for (others in listOf(true, false)) for (files in listOf("off", "folders", "all")) {
                val on = { k: String -> if (k in c) c[k] else others }
                val was = OldSwitches.Old(files, setOf("Download", " My"), emptySet(), on)
                for (subject in listOf("local:a", "ext:a")) for (base in levels) for (a in samples) {
                    val remote = subject.startsWith("ext:"); val next = OldSwitches.convert(base, was, remote); assertTrue(next.valid)
                    val e = ToolEffects.of(id) { ToolEffects.arg(id, a, it) }!!; val t = CageTarget.of(id, e, a, setOf("a.app"), null)
                    fun judge(r: CageRecord, web: Boolean, notif: Boolean, new: Boolean): CageGate.Decision {
                        val s = Cage.snapshot(subject, true, r, Level.Z, now, true, web, notif, false, false)
                        return CageGate.decide(CageGate.Query(id, e, t, !remote, r, s, now, sharedWorkspace = false, needs = if (new) Feature.of(id, needs[id].orEmpty()) else emptySet()))
                    }
                    val before = judge(base, on("allow_web") != false, on("allow_notif") != false, false); val after = judge(next, true, true, true)
                    val final = files(id, after.verdict, if (next.inside == null) "all" else if (next.inside!!.isEmpty()) "off" else "folders", next.inside.orEmpty(), a, e)
                    val v = old(id, before.verdict, on, remote, files, a, e); compared++
                    val at = "$id $subject ${base.level} $files $c $a"
                    assertTrue("变宽了：$at 原来 $v 现在 $final", rank.indexOf(final) >= rank.indexOf(v))
                    if (v == ASK && after.verdict == ASK) { assertTrue(at, before.grants.containsAll(after.grants)); assertTrue(at, before.rememberable || !after.rememberable) }
                    if (final != v) stricter.getOrPut(id) { sortedSetOf() }.add("$v→$final " + c.entries.filter { it.value != true }.joinToString { (k, x) -> "$k=${x ?: "未设置"}" } + (if (files == "all") "" else " files=$files") + " $a")
                }
            }
        }
        println("COMPARED $compared"); for ((id, s) in stricter) println("STRICTER $id ${s.size} ${s.take(3)}")
        System.getProperty("fds.toolbook.out")?.let { File("$it.limits").writeText("$compared\n" + stricter.entries.joinToString("\n") { (id, s) -> "$id ${s.size}\n   " + s.take(6).joinToString("\n   ") }) }
    }

    @Test fun recordsKeepLimitsAndLooseningNeedsConfirmation() {
        val r = CageRecord(Level.Z, fallback = Level.CHAT, off = setOf(Feature.TOUCH), inside = setOf("Download", " My"))
        assertEquals(r, Cage.decode(Cage.encode(r))); assertEquals(CageRecord(Level.T, inside = emptySet()), Cage.decode(Cage.encode(CageRecord(Level.T, inside = emptySet()))))
        assertEquals("2", Cage.encode(CageRecord(Level.T))["v"].toString())
        fun w(n: CageRecord) = Cage.widens(r, n, Level.Z, now, false)
        assertFalse(w(r)); assertFalse(w(r.copy(off = r.off + Feature.READ))); assertFalse(w(r.copy(inside = setOf("Download/FDS")))); assertFalse(w(r.copy(inside = emptySet())))
        assertTrue(w(r.copy(off = emptySet()))); assertTrue(w(r.copy(inside = null))); assertTrue(w(r.copy(inside = setOf("Download", "Pictures"))))
        for (bad in listOf("", "../a", "/data", "a\u0000")) assertFalse(bad, CageRecord(inside = setOf(bad)).valid)
    }

    /** 同一份旧设置换算两次，结果不变，不会越换越宽。 */
    @Test fun convertingTwiceChangesNothing() {
        for (files in listOf("off", "folders", "all")) for (x in listOf(true, false, null)) for (remote in listOf(true, false)) {
            val o = OldSwitches.Old(files, setOf("Download"), setOf("com.a.b", "坏名字"), { x }); val once = OldSwitches.convert(CageRecord(Level.G), o, remote)
            assertEquals(once, OldSwitches.convert(once, o, remote)); assertFalse(Cage.widens(CageRecord(Level.G), once, Level.Z, now, false))
            assertEquals(setOf(Ban(Ban.ALL, Kind.APP, "com.a.b")), OldSwitches.common(o))
        }
    }

    private fun verdict(id: String, r: CageRecord, a: JsonObject, subject: String = "local:a", at: CageClock = now, apps: Set<String> = setOf("a.app"), remembered: Boolean = false, lends: Boolean = false): Verdict {
        val e = ToolEffects.of(id) { ToolEffects.arg(id, a, it) }!!
        return CageGate.decide(CageGate.Query(id, e, CageTarget.of(id, e, a, apps, null), subject.startsWith("local:"), r, Cage.snapshot(subject, true, r, Level.Z, at, true, true, true, false, false), at,
            sharedWorkspace = false, remembered = remembered, lends = lends, needs = Feature.of(id, needs[id].orEmpty()))).verdict
    }
    private val file = args("path" to "Pictures/a.txt")

    @Test fun eachAbilityCanBeSetOnItsOwn() {
        val t = CageRecord(Level.T); val z = CageRecord(Level.Z, fallback = Level.CHAT); val tap = args("text" to "好")
        fun m(r: CageRecord, c: Cls, x: ToolEffects.Rule) = r.copy(modes = r.modes + (c to x))
        assertEquals(DIRECT, verdict("fs.read", t, file)); assertEquals(ASK, verdict("fs.read", m(t, Cls.D2, ToolEffects.Rule.ASK), file)); assertEquals(DENY, verdict("fs.read", m(t, Cls.D2, ToolEffects.Rule.DENY), file))
        assertEquals(ASK, verdict("fs.read", z, file)); assertEquals(DIRECT, verdict("fs.read", m(z, Cls.D2, ToolEffects.Rule.DIRECT), file))
        assertEquals(ASK, verdict("screen.tap", m(t, Cls.B, ToolEffects.Rule.ASK), tap)); assertEquals(DIRECT, verdict("screen.tap", m(z, Cls.B, ToolEffects.Rule.DIRECT), tap))
        // 只动这一项，别的不跟着变
        assertEquals(ASK, verdict("screen.tap", m(z, Cls.D2, ToolEffects.Rule.DIRECT), tap))
        // 谨慎级默认没有系统命令，单独放开后每次询问
        val stop = args("package" to "com.a.b"); assertEquals(DENY, verdict("shizuku.force_stop", z, stop)); assertEquals(ASK, verdict("shizuku.force_stop", m(z, Cls.C2, ToolEffects.Rule.ASK), stop))
        // 删除始终询问；外部 AI 记住过的工具，改为询问后重新询问
        assertEquals(ASK, verdict("fs.delete", m(z, Cls.D2, ToolEffects.Rule.DIRECT), args("path" to "Pictures/a.txt")))
        val g = CageRecord(Level.G); assertEquals(DIRECT, verdict("fs.read", g, file, "ext:a", remembered = true)); assertEquals(ASK, verdict("fs.read", m(g, Cls.D2, ToolEffects.Rule.ASK), file, "ext:a", remembered = true))
        // 禁令和范围在前
        assertEquals(DENY, verdict("fs.read", m(t, Cls.D2, ToolEffects.Rule.DIRECT).copy(bans = setOf(Ban("D2", null, ""))), file)); assertEquals(DENY, verdict("fs.read", m(t, Cls.D2, ToolEffects.Rule.DIRECT).copy(inside = setOf("Download")), file))
    }

    @Test fun looserSettingsEndWithTheLevel() {
        val r = CageRecord(Level.T, boot = 3, deadline = 2_000, fallback = Level.Z, modes = mapOf(Cls.P2 to ToolEffects.Rule.DIRECT, Cls.D2 to ToolEffects.Rule.DENY)); val late = CageClock(3, 3_000)
        assertEquals(ToolEffects.Rule.ASK, r.mode(Level.Z, Cls.P2)); assertEquals(DENY, verdict("fs.read", r, file, at = late)); assertEquals(mapOf(Cls.D2 to ToolEffects.Rule.DENY), r.modesAt(Level.Z))
        val g = CageRecord(Level.G, boot = 3, deadline = 2_000, fallback = Level.Z, modes = mapOf(Cls.D2 to ToolEffects.Rule.DIRECT)); assertEquals(DIRECT, verdict("fs.read", g, file)); assertEquals(ASK, verdict("fs.read", g, file, at = late))
        // 到期以后再申请名单，也不会把当初的放宽带回来
        assertEquals(emptyMap<Cls, ToolEffects.Rule>(), AccessAsk(Level.G, Lists(setOf("a.app"))).next(g, Level.Z, true).modes)
        assertEquals(ToolEffects.Rule.DENY, CageRecord(Level.CHAT, fallback = Level.CHAT, modes = mapOf(Cls.D2 to ToolEffects.Rule.DIRECT)).mode(Level.CHAT, Cls.D2))
    }

    @Test fun abilitiesAreSavedAndLooseningIsNoticed() {
        val g = CageRecord(Level.G); fun of(vararg p: Pair<Cls, ToolEffects.Rule>) = g.copy(modes = p.toMap())
        for (r in listOf(of(Cls.B to ToolEffects.Rule.DIRECT, Cls.F to ToolEffects.Rule.DENY), of(Cls.C2 to ToolEffects.Rule.ASK).copy(off = setOf(Feature.READ), inside = setOf("Download")))) assertEquals(r, Cage.decode(Cage.encode(r)))
        assertEquals("4", Cage.encode(of(Cls.B to ToolEffects.Rule.ASK))["v"].toString()); assertFalse(of(Cls.A to ToolEffects.Rule.ASK).valid); assertFalse(of(Cls.B to ToolEffects.Rule.SPECIAL).valid)
        fun w(a: CageRecord, b: CageRecord) = Cage.widens(a, b, Level.Z, now, false)
        assertTrue(w(g, of(Cls.B to ToolEffects.Rule.DIRECT))); assertTrue(Cage.needsIdentity(g, of(Cls.B to ToolEffects.Rule.DIRECT))); assertFalse(w(g, of(Cls.B to ToolEffects.Rule.ASK))); assertFalse(w(g, of(Cls.B to ToolEffects.Rule.DENY)))
        assertTrue(w(of(Cls.B to ToolEffects.Rule.DENY), g)); assertTrue(w(of(Cls.C2 to ToolEffects.Rule.DENY), of(Cls.C2 to ToolEffects.Rule.ASK)))
        // 禁止的能力不能靠一次性申请绕过，范围以外的文件夹也不能申请
        assertFalse(CageGate.acceptsTemp(of(Cls.B to ToolEffects.Rule.DENY), Lists(setOf("a.app")))); assertFalse(CageGate.acceptsTemp(g.copy(inside = setOf("Download")), Lists(folders = setOf("Pictures")))); assertTrue(CageGate.acceptsTemp(g.copy(inside = setOf("Download")), Lists(folders = setOf("Download/a"))))
        // 受托的角色能做更多时，不能委托
        val t = CageRecord(Level.T); assertEquals(DIRECT, verdict("fds.task", t, args("task" to "x"), "ext:a")); assertEquals(DENY, verdict("fds.task", t, args("task" to "x"), "ext:a", lends = true))
    }

    @Test fun scopesMeetInTheMiddle() {
        assertNull(PhoneScope.both(null, null)); assertEquals(setOf("A"), PhoneScope.both(null, setOf("A"))); assertEquals(emptySet<String>(), PhoneScope.both(setOf("A"), setOf("B")))
        assertEquals(setOf("A/b", "C"), PhoneScope.both(setOf("A", "C"), setOf("A/b", "C", "D"))); assertEquals(emptySet<String>(), PhoneScope.both(emptySet(), null))
    }

    @Test fun thePageShowsAndChangesOneThingAtATime() {
        val all = setOf(Feature.READ, Feature.TOUCH, Feature.TYPE, Feature.IMAGE); val g = CageRecord(Level.G, off = all + Feature.ADVANCED + Feature.CLIPBOARD, inside = emptySet())
        for (c in listOf(Cls.B, Cls.C2, Cls.D2)) assertEquals(ToolEffects.Rule.DENY, app.fds.Ability.shown(g, c))
        assertEquals(ToolEffects.Rule.LISTED, app.fds.Ability.shown(g, Cls.F)); val b = app.fds.Ability.set(g, Cls.B, ToolEffects.Rule.LISTED)
        assertEquals(setOf(Feature.ADVANCED, Feature.CLIPBOARD), b.off); assertTrue(b.modes.isEmpty()); assertEquals(emptySet<String>(), b.inside); assertNull(app.fds.Ability.set(g, Cls.D2, ToolEffects.Rule.ASK).inside)
        assertEquals(mapOf(Cls.F to ToolEffects.Rule.DENY), app.fds.Ability.set(g, Cls.F, ToolEffects.Rule.DENY).modes); assertEquals(CageRecord(Level.G), app.fds.Ability.reset(g)); assertTrue(app.fds.Ability.changes(CageRecord(Level.G)).isEmpty())
        assertEquals(setOf(Feature.READ), app.fds.Ability.set(CageRecord(Level.G, off = setOf(Feature.READ)), Cls.B, ToolEffects.Rule.ASK).off)
    }
}
