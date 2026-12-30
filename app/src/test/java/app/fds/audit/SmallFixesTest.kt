package app.fds.audit

import app.fds.Attachments
import app.fds.ConversationStore
import app.fds.Examples
import app.fds.Projects
import app.fds.local.LocalBackend
import app.fds.relay.LinkKeeper
import app.fds.tools.dev.Ship
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 1.9.351 第三批：附件、范例、失败的对话、项目模板、构建识别、中断记录。 */
class SmallFixesTest {
    @Test fun nothingIsDroppedQuietly() {
        val now = (1..8).map { File("/i/$it") }; val (kept, over) = Attachments.fit(now, (8..12).map { File("/i/$it") })
        assertEquals((1..10).map { "$it" }, kept.map { it.name }); assertEquals(listOf("11", "12"), over.map { it.name })
        val full = (1..Examples.MAX).map { Examples.Ex(it.toLong(), "q$it", "a") }
        assertNull(Examples.room(full, Examples.Ex(999, "新", "a"))); assertEquals(Examples.MAX, Examples.room(full, Examples.Ex(999, "q1", "a"))!!.size)
    }

    @Test fun failedTurnsAreShownButNeverSentToTheModel() {
        val f = File(Files.createTempDirectory("c").toFile(), "chat.json"); val s = ConversationStore(f)
        s.add("你好", emptyList(), "您好"); s.addFailed("查天气", "网络不可用"); s.addFailed("查天气", "网络不可用")
        assertEquals(listOf(false, true), s.view().map { it.failed }); assertEquals(2, s.history().size)
        assertTrue(ConversationStore(f).view().last().failed)
        s.add("查天气", emptyList(), "晴"); assertEquals(listOf("您好", "晴"), s.view().map { it.answer })
    }

    @Test fun templatesCarryNoProgress() {
        val p = Projects.Project("1", "团", "目标", mutableListOf(), "", "story", state = "阿明：HP 3，秘密身份")
        val t = Projects.exportTemplate(p, false); assertFalse(t, "阿明" in t); assertEquals(Projects.kind("story").state, Projects.parseTemplate(t)!!.state)
    }

    @Test fun theRightBuildIsFound() {
        assertEquals(1, Ship.mainBuild(listOf("FDS Security Emulator", "Public CI", "Launcher Test"))); assertEquals(0, Ship.mainBuild(listOf("构建安装包")))
        assertEquals(1, Ship.mainBuild(listOf("Unit test", "main"))); assertEquals(-1, Ship.mainBuild(emptyList()))
        assertEquals("只有发布流程时用它", 0, Ship.mainBuild(listOf("Build and distribute FDS", "Launcher Test").take(1)))
    }

    @Test fun localModelKeepsTheWholeTask() {
        // 0、1 是旧对话，2 是这次的任务，3 起是执行过程
        assertEquals(listOf(2, 3, 4, 5), LocalBackend.fill(listOf(50, 900, 700, 20, 300, 30), setOf(2, 5), 400)); assertEquals(listOf(2, 5), LocalBackend.fill(listOf(50, 900, 700, 20, 300, 30), setOf(2, 5), 0))
    }

    @Test fun interruptionsSurviveOtherProcesses() {
        val saved = "300\t三\n100\t一"; val all = LinkKeeper.merge(saved, listOf(400L to "四", 300L to "三"))
        assertEquals(listOf("四", "三", "一"), all.map { it.second }); assertEquals(all, LinkKeeper.merge(all.joinToString("\n") { "${it.first}\t${it.second}" }, emptyList()))
    }
}
