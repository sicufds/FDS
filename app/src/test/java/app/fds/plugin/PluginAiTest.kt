package app.fds.plugin

import app.fds.LogTasks
import app.fds.RecordFeed
import app.fds.core.ai.ToolGroups
import app.fds.core.cage.Ban
import app.fds.core.cage.Cage
import app.fds.core.cage.CageClock
import app.fds.core.cage.CageGate
import app.fds.core.cage.CageNetworkPolicy.Level
import app.fds.core.cage.CageRecord
import app.fds.core.cage.CageTarget
import app.fds.core.cage.Recipient
import app.fds.core.cage.ToolEffects
import app.fds.relay.RelayLogic
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.*
import org.junit.Test

/** 聊天里运行插件、常用插件、插件的任务记录。 */
class PluginAiTest {
    private val all = listOf("a" to "整理下载", "b" to "整理相册", "c" to "锁定课堂", "d" to "记账插件")

    @Test fun aNameMustPointToExactlyOne() {
        assertEquals("a", PluginAi.match(all, "整理下载")); assertEquals("a", PluginAi.match(all, "「整理下载」")); assertEquals("a", PluginAi.match(all, "整理下载插件"))
        assertEquals("c", PluginAi.match(all, "课堂")); assertEquals("d", PluginAi.match(all, "记账插件")); assertEquals("d", PluginAi.match(all, "记账")); assertEquals("b", PluginAi.match(all, "b"))
        for (x in listOf("整理", "", "  ", "没有的")) assertNull(x, PluginAi.match(all, x))
        assertNull("两个同名的不能猜", PluginAi.match(all + ("e" to "锁定课堂"), "锁定课堂"))
    }

    @Test fun longOutputKeepsItsEnd() {
        assertEquals(listOf("1", "2"), PluginAi.tail(listOf("1", "2"))); val l = PluginAi.tail((1..500).map { "第 $it 行" }); assertEquals(60, l.size); assertEquals("第 500 行", l.last())
        assertTrue(PluginAi.tail(List(60) { "字".repeat(900) }).let { it.isNotEmpty() && it.sumOf(String::length) <= 6_000 })
        assertTrue(PluginAi.isNote(PluginAi.note("锁定课堂"))); assertFalse(PluginAi.isNote("运行锁定课堂"))
        assertTrue("第 3 行" in PluginAi.report("x", PluginSession.Outcome(false, "坏了", 3), listOf("印")))
    }

    @Test fun theOnesUsedMostComeFirst() {
        val r = "a b a c c c d b".split(' '); assertEquals(listOf("c", "b", "a"), PluginUse.rank(r, 3, setOf("a", "b", "c", "d"))); assertEquals("删掉的不列", listOf("b", "a", "d"), PluginUse.rank(r, 3, setOf("a", "b", "d")))
        assertTrue(PluginUse.rank(emptyList(), 3, setOf("a")).isEmpty())
    }

    // ---- 谁能启动 ----

    private fun gate(id: String, local: Boolean, level: Level, bans: Set<Ban> = emptySet()): CageGate.Decision {
        val r = CageRecord(level, fallback = Level.CHAT, bans = bans); val e = ToolEffects.of(id) { "" }!!; val now = CageClock(1, 1000); val a = buildJsonObject { }
        return CageGate.decide(CageGate.Query(id, e, CageTarget.of(id, e, a, null, null), local, r, Cage.snapshot(if (local) "local:a" else "ext:a", true, r, Level.Z, now, false, true, true, false, false), now))
    }
    @Test fun onlyAgentsOnThisPhoneCanStartOne() {
        for (id in PluginTool.IDS) {
            for (l in listOf(Level.Z, Level.G, Level.T)) { assertEquals("$id $l", if (id == "plugin.make") CageGate.Verdict.ASK else CageGate.Verdict.DIRECT, gate(id, true, l).verdict); assertEquals("外面的 AI 和插件自己都不行", CageGate.Verdict.DENY, gate(id, false, l).verdict) }
            assertEquals(CageGate.Verdict.DENY, gate(id, true, Level.CHAT).verdict)
            assertNotNull(PluginManifest("x", "x", "", 1, PluginPermission.values().toSet(), emptySet()).refuse(id, buildJsonObject { }))
            assertEquals("plugin", ToolGroups.groupOf(id)?.id)
        }
        assertTrue("plugin" in ToolGroups.forText("运行锁定课堂插件"))
        val d = app.fds.core.tool.ToolDescriptor("plugin.run", 1, "运行插件", "x", buildJsonObject { }, app.fds.core.tool.RiskLevel.LOW, emptySet(), app.fds.core.tool.ApprovalMode.NEVER, 1, false)
        assertFalse("不列给外面的 AI", "plugin.run" in RelayLogic.toolGuide(listOf(d)))
    }

    @Test fun outputIsHeldBackWhenNotificationsWereRead() {
        for (id in listOf("plugin.run", "plugin.result", "plugin.call")) { val e = ToolEffects.of(id) { "" }!!
            assertTrue(ToolEffects.delivery(id, e, Recipient.OWN_CLOUD_MODEL).isNotEmpty()); assertTrue(ToolEffects.delivery(id, e, Recipient.OWN_CLOUD_MODEL, notificationVisible = false).isEmpty()) }
        val out = ToolEffects.withheld("plugin.run", JsonObject(mapOf("plugin" to JsonPrimitive("甲"), "state" to JsonPrimitive("运行完成"), "output" to JsonPrimitive("秘密"))))
        assertEquals("运行完成", (out["state"] as JsonPrimitive).content); assertFalse("秘密" in out.toString())
    }

    // ---- 任务记录 ----

    private val log = """
        12-27 10:00:00  —— 新任务：整理文件
        12-27 10:00:01  —— 插件任务：「甲」（露米启动）
        12-27 10:00:02  AI 请求：file.op {}
        12-27 10:00:03  「甲」AI 请求：fs.list {}
        12-27 10:00:03  —— 插件任务：「甲 2」
        12-27 10:00:04  「甲 2」插件命令：file ls
        12-27 10:00:05  「甲」运行结果：插件运行完成
        12-27 10:00:06  AI 回复：好了
        12-27 10:00:09  「甲 2」运行结果：插件出错（第 2 行）：坏了
        12-27 10:01:00  —— 插件任务：「乙」
        12-27 10:01:02  「乙」AI 请求：screen.tap {}
    """.trimIndent() + "\n"

    @Test fun mixedLinesGoBackToTheirOwnTask() {
        val t = LogTasks.split(log); assertEquals(listOf("整理文件", "插件「甲」", "插件「甲 2」", "插件「乙」"), t.map { it.title })
        assertEquals("好了", t[0].result); assertEquals(1, t[0].calls); assertEquals("插件运行完成", t[1].result); assertEquals("露米启动", t[1].by); assertEquals("", t[2].by); assertEquals(4L, t[1].seconds)
        assertEquals(listOf(LogTasks.Outcome.DONE, LogTasks.Outcome.DONE, LogTasks.Outcome.FAILED, LogTasks.Outcome.OPEN), t.map(LogTasks::outcome))
        assertEquals("plugin", LogTasks.kind(t[1])); assertFalse("问 AI" in LogTasks.summary(t[1])); assertTrue(LogTasks.hints(t[3]).isEmpty())
    }

    @Test fun deletingOneLeavesTheOthersWhole() {
        val left = LogTasks.without(log, "12-27 10:00:01", "插件「甲」"); assertEquals(log.lines().filterNot { "「甲」" in it }.joinToString("\n"), left)
        val rest = LogTasks.without(log, "12-27 10:00:00", "整理文件"); assertEquals(listOf("插件「甲」", "插件「甲 2」", "插件「乙」"), LogTasks.split(rest).map { it.title })
    }

    @Test fun aRunningPluginIsNotListedAsUnfinished() {
        val now = java.util.Calendar.getInstance().apply { clear(); set(2026, 11, 27, 11, 0, 0) }.timeInMillis
        assertEquals(4, RecordFeed.tasks(log, now).size); val l = RecordFeed.tasks(log, now, setOf("乙", "甲")); assertEquals(3, l.size); assertTrue(l[1].note, l[1].note.startsWith("露米启动 · 插件运行完成"))
    }
}
