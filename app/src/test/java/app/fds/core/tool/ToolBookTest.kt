package app.fds.core.tool

import app.fds.core.ai.ToolGroups
import app.fds.core.cage.*
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.policy.ToolConsent
import app.fds.plugin.PluginManifest
import app.fds.plugin.PluginPermission
import app.fds.relay.RelayLogic
import app.fds.relay.Remember
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * 统一登记（ToolBook）得出的结果，和 1.9.353 分散在各处的旧表逐条相同。
 * 只有三行有意不同，都是更严：指挥另一台手机的两个工具和独立计算，外部 AI 本来就会被拒，现在也不再列给它看、在判断时一并拒绝。
 * toolbook.txt 是用旧代码算出来的，每家工具一行摘要，包含登记内容，和各种参数、级别、来源下的判断结果。
 * 有意改变某个工具时，更新那一行，改动就会明白地出现在提交里；想看差别，用 -Dfds.toolbook.out=文件 在两个版本各导出一份全文再比较。
 */
class ToolBookTest {
    private fun args(vararg a: Pair<String, String>) = JsonObject(a.associate { it.first to JsonPrimitive(it.second) })
    private val samples = listOf(args(), args("path" to "files/a.npk", "out" to "files/b"), args("path" to "Download/FDS/a.txt"), args("path" to "files/a.png", "out" to "/sdcard/DCIM/b.png"),
        args("from" to "Download/a", "to" to "../x"), args("paths" to "/data/a"), args("package" to "com.a.b", "path" to "files/x"), args("package" to "com.a.b", "area" to "obb"), args("package" to "bad"),
        args("url" to "https://ok.com/x"), args("url" to "geo:0,0?q=a", "json" to "{}"), args("url" to "https://no.net", "upload" to "files/a", "method" to "POST"), args("url" to "https://no.net", "save_to" to "Download/a"),
        args("repo" to "Me/Repo"), args("repo" to "sicufds/fds-releases"), args("path" to "repos/FDS/a.kt"), args("action" to "open"), args("action" to "notifications"), args("command" to "pm list packages"), args("command" to "am force-stop com.a.b"), args("server" to "x"),
        JsonObject(mapOf("files" to JsonArray(listOf(JsonPrimitive("Download/FDS/a"), JsonPrimitive("Pictures/b"))))),
        JsonObject(mapOf("script" to JsonPrimitive("files/a.py"), "inputs" to JsonArray(listOf(JsonPrimitive("手机:Download/a.csv"))))))

    private fun str(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun <T> set(s: Collection<T>) = s.map { it.toString() }.sorted().joinToString("+").ifEmpty { "-" }

    private fun plugin(id: String): String {
        fun m(p: Set<PluginPermission>) = PluginManifest("a", "a", "a", 1, p, setOf("ok.com"))
        m(PluginPermission.values().toSet()).refuse(id, args())?.let { return "never:" + it.take(12) }
        return PluginPermission.values().filter { p -> m(PluginPermission.values().toSet() - p).refuse(id, args()) != null }.let(::set)
    }

    private fun judged(id: String): String {
        val out = StringBuilder(); val now = CageClock(3, 1000)
        val records = listOf(CageRecord(Level.Z, fallback = Level.CHAT), CageRecord(Level.G, lists = Lists(setOf("a.app", "com.a.b"), setOf("Download/FDS"), setOf("me/repo"), setOf("ok.com"))), CageRecord(Level.T), CageRecord(Level.DPM),
            CageRecord(Level.T, bans = setOf(Ban("D2", Kind.FOLDER, "Download/FDS/sub"), Ban("B", Kind.APP, "com.a.b"))))
        for (a in samples) {
            val e = ToolEffects.of(id) { ToolEffects.arg(id, a, it) }
            out.append("\n").append(a).append(" E=").append(e?.let { "${it.main} ${set(it.classes)} ${set(it.network)} ${set(it.holds)}" })
            for (p in listOf(setOf(PluginPermission.TOOLS), emptySet())) out.append(" P=").append(PluginManifest("a", "a", "a", 1, p, setOf("ok.com")).refuse(id, a))
            if (e == null) continue
            for ((visible, opens) in listOf(setOf("a.app") to null, null to "com.x.y", setOf("a.app", "b.app") to "com.a.b")) {
                val t = CageTarget.of(id, e, a, visible, opens)
                out.append("\n  T=").append(Kind.values().joinToString { k -> "$k:" + set(t.known[k].orEmpty()) }).append(" ?").append(set(t.unknown))
                for (r in records) for (local in listOf(true, false)) for (more in listOf(false, true)) {
                    val s = Cage.snapshot(if (local) "local:a" else "ext:a", true, r, Level.Z, now, r.level == Level.DPM, true, true, false, false)
                    val d = CageGate.decide(CageGate.Query(id, e, t, local, r, s, now, strict = more, sharedWorkspace = more, remembered = more))
                    out.append(" ").append(d.verdict).append(set(d.asks)).append(set(d.grants.map { g -> "${g.cls}${g.kind}${g.value}" })).append(d.rememberable).append(d.reason.take(20))
                }
            }
        }
        for (k in Kind.values()) out.append("\n").append(CageTarget.hits(id, k, "Download", "Download/FDS"))
        for (c in Cls.values()) out.append(" ").append(CageTarget.kindOf(c, id))
        for (h in listOf("https://ok.com/a", "http://ok.com")) out.append("\n").append(Remember.key(id, h)).append(Remember.key(id, h, true))
        return out.toString()
    }

    private fun line(id: String): String {
        val e = ToolEffects.of(id) { "" }
        val remember = when (id) { in Remember.ONCE -> "once"; in Remember.SITE -> "site"; in Remember.TOOL -> "tool"; in Remember.APP -> "app"; else -> "-" }
        val d = ToolDescriptor(id, 1, id, "", JsonObject(emptyMap()), RiskLevel.LOW, emptySet(), ApprovalMode.NEVER, 1000, true)
        val told = "\n$id [只读]" in RelayLogic.toolGuide(listOf(d)).replace("\n  ", "\n")
        val j = judged(id); System.getProperty("fds.toolbook.dump")?.let { File(it).appendText("== $id$j\n") }
        val sum = MessageDigest.getInstance("SHA-256").digest(j.toByteArray()).take(5).joinToString("") { "%02x".format(it) }
        return listOf(id, e?.let { "${it.main}:${set(it.classes)}" }, e?.let { set(it.network) }, e?.let { set(it.holds) },
            e?.let { set(listOfNotNull("delegates".takeIf { _ -> it.delegates }, "account".takeIf { _ -> it.userAccount }, it.accountService, "fds".takeIf { _ -> it.touchesFds })) },
            remember, if (ToolConsent.each(id)) "confirm" else "-", ToolGroups.groupOf(id)?.id ?: "-", plugin(id), if (told) "told" else "hidden", sum).joinToString(" ")
    }

    @Test fun sameAsTheOldTables() {
        val ids = (ToolEffects.ids + ToolEffects.ROUTED + setOf("fds", "own.x", "nope")).sorted()
        val now = ids.groupBy { it.substringBefore('.') }.mapValues { (_, l) -> l.map(::line) }
        fun sum(l: List<String>) = MessageDigest.getInstance("SHA-256").digest(l.joinToString("\n").toByteArray()).take(5).joinToString("") { "%02x".format(it) }
        System.getProperty("fds.toolbook.out")?.let { f -> File(f).writeText(now.values.flatten().joinToString("\n") + "\n"); File("$f.sum").writeText(now.entries.joinToString("\n") { it.key + " " + sum(it.value) } + "\n") }
        val old = javaClass.getResource("/toolbook.txt")!!.readText().trim().lines().associate { it.substringBefore(' ') to it.substringAfter(' ') }
        assertEquals(old.keys, now.keys)
        for ((family, l) in now) assertEquals("$family 与登记基准不同，现在是：\n" + l.joinToString("\n") + "\n有意改变时更新 toolbook.txt", old[family], sum(l))
    }

    /** 工具包都存在；没登记的工具进不了正式的工具表；只给插件的工具不出现在清单里。 */
    @Test fun nothingIsRegisteredWithoutAnEntry() {
        val packs = ToolGroups.ALL.map { it.id }.toSet() + ToolGroups.LEGACY
        for (id in ToolBook.ids) ToolBook[id]!!.let { assertTrue(id, it.pack == null || it.pack in packs) }
        class Fake(id: String) : Tool {
            override val descriptor = ToolDescriptor(id, 1, id, "", JsonObject(emptyMap()), RiskLevel.LOW, emptySet(), ApprovalMode.NEVER, 1000, true)
            override fun describeAction(arguments: JsonObject) = ""
            override fun execute(arguments: JsonObject) = arguments
        }
        val r = ToolRegistry(strict = true); for (id in listOf("calc.eval", "file.read", "brand.new", "screen.watch")) r.register(Fake(id))
        assertEquals(listOf("brand.new"), r.unlisted); assertNull(r.get("brand.new"))
        assertNotNull(r.get("screen.watch")); assertEquals(listOf("calc.eval", "file.read"), r.descriptors().map { it.id })
    }

    /** 写错的工具名：能认出是哪一包就打开那一包，认不出的不猜。 */
    @Test fun misspelledNamesOpenTheRightPack() {
        for ((id, pack) in listOf("screen.press" to "screen", "gh.commit" to "code", "own.a.b" to "own")) assertEquals(id, pack, ToolGroups.groupOf(id)?.id)
        for (id in listOf("file.copy", "web.open", "code.test", "nope", "nope.x", "fs.nope")) assertNull(id, ToolGroups.groupOf(id))
    }
}
