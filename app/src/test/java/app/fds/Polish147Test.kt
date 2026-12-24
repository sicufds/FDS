package app.fds

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** 1.9.41~1.9.46 改动的回归测试。 */
class Polish147Test {
    private fun tmp() = File.createTempFile("fds_t", ".json").also { it.delete() }

    @Test fun followUpAfterOfferIsTask() {
        assertTrue(TaskShape.followUp("试试", "要我按这个描述生成一张试试吗？"))
        assertTrue(TaskShape.followUp("好的！", "要不要我帮你整理一下？"))
        assertFalse(TaskShape.followUp("试试", "今天天气不错。"))
        assertFalse(TaskShape.followUp("今天好累啊", "要我陪你聊聊吗？"))
        assertFalse(TaskShape.fastChat("试试", false, "要我画一张吗？"))
        assertTrue(TaskShape.fastChat("今天好累啊", false, ""))
    }

    @Test fun toolNamesAndPathsAreTasks() {
        assertFalse(TaskShape.isChat("用 tex.unit 看看有哪些单位"))
        assertFalse(TaskShape.isChat("把 files/a.txt 整理一下"))
        assertTrue(TaskShape.isChat("陪我聊聊"))
    }

    @Test fun editFuzzyIndent() {
        val text = "def f():\n    x = 1\n    return x\n"
        val hit = app.fds.tools.device.fuzzyFind(text, "x = 1\nreturn x")
        assertNotNull(hit)
        assertEquals("    x = 1\n    return x", hit!!.second)
        assertNull(app.fds.tools.device.fuzzyFind("a\nb\na\nb\n", "a\nb"))  // 不唯一就不猜
        assertTrue(app.fds.tools.device.nearestHint(text, "return y").contains("第 3 行"))
    }

    @Test fun userPartDropsSystemBlocks() {
        val t = "【专注台】你和用户……一大段说明\n\n【方向板】……\n\n把洪魔的译名查一遍"
        assertEquals("把洪魔的译名查一遍", EpisodeStore.userPart(t))
        assertEquals("普通的一句话", EpisodeStore.userPart("普通的一句话"))
    }

    @Test fun episodesMergeNearDuplicatesButKeepNumbers() {
        val s = EpisodeStore(tmp())
        s.archiveTurn("帮我把永恒十字军的马匪改成紫色阵营并且左右翻转", "做好了", 1L)
        s.archiveTurn("帮我把永恒十字军的马匪改成紫色阵营并且左右翻转吧", "做好了", 2L)
        assertEquals(1, s.size())
        s.archiveTurn("第1个问题关于猫咪的饮食和作息安排", "答1", 3L)
        s.archiveTurn("第2个问题关于猫咪的饮食和作息安排", "答2", 4L)
        assertEquals(3, s.size())
    }

    @Test fun recallDropsWeakMatches() {
        val s = EpisodeStore(tmp())
        s.archiveTurn("帮我订周六去米兰的火车票", "选好了 9 点的车", 1L)
        s.archiveTurn("周六晚上吃什么", "可以吃披萨", 2L)
        val got = s.recall("去米兰的火车票买好了吗")
        assertTrue(got.isNotEmpty())
        assertTrue(got.all { it.text.contains("米兰") })
    }

    @Test fun factReplacesOlderVersion() {
        val m = MemoryStore(tmp()) { 1L }
        assertEquals(MemoryStore.AddResult.OK, m.addFactByAi("用户常用的浏览器是 Chrome 浏览器"))
        assertEquals(MemoryStore.AddResult.OK, m.addFactByAi("用户常用的浏览器是 Firefox 浏览器"))
        assertEquals(1, m.facts().size)
        assertTrue(m.facts()[0].text.contains("Firefox"))
    }
}
