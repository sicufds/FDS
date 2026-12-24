package app.fds

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class EpisodeStoreTest {
    private fun tmp() = File.createTempFile("epi", ".json").also { it.delete() }

    @Test fun recallsRelatedOnly() {
        val f = tmp()
        val s = EpisodeStore(f)
        s.archiveTurn("帮我订周六去米兰的火车票", "已经打开 Trenitalia，选好了 9 点的车", 1L)
        s.archiveTurn("今天天气怎么样", "罗马晴，18 度", 2L)
        s.add("outing", "出门逛了B站：看到一个讲火车模型的视频，很治愈")
        val got = s.recall("上次那个去米兰的火车票")
        assertTrue(got.isNotEmpty())
        assertTrue(got.first().text.contains("米兰") || got.any { it.text.contains("米兰") })
        assertTrue(got.none { it.text.contains("天气") })
        // 存盘后还能读回来
        assertEquals(3, EpisodeStore(f).size())
    }

    @Test fun skipsSecrets() {
        val s = EpisodeStore(tmp())
        s.add("note", "我的密码是 abc12345")
        assertEquals(0, s.size())
    }

    @Test fun evictionArchives() {
        val c = ConversationStore(tmp())
        val e = EpisodeStore(tmp())
        c.onEvict = { t -> e.archiveTurn(t.task, t.answer, t.timeMs) }
        repeat(ConversationStore.MAX_TURNS_KEPT + 3) { c.add("第${it}个问题关于猫咪", emptyList(), "回答$it") }
        assertEquals(3, e.size())
    }
}

class MemoryTagsTest {
    @Test fun stripsTagLine() {
        val (a, t) = MemoryTags.parse("好的，票订好了。\n〔标签：出行,米兰,火车票〕")
        assertEquals("好的，票订好了。", a)
        assertEquals(listOf("出行", "米兰", "火车票"), t)
        assertEquals("没有标签", MemoryTags.parse("没有标签").first)
    }

    @Test fun synonymsMeetViaCategory() {
        val s = EpisodeStore(File.createTempFile("epi", ".json").also { it.delete() })
        s.archiveTurn("帮我看看明天去佛罗伦萨的高铁", "有 8 点和 10 点两班", 1L)
        s.archiveTurn("推荐一部电影", "可以看《星际穿越》", 2L)
        val got = s.recall("之前查的那趟火车")
        assertEquals(1, got.size)
        assertTrue(got[0].tags.contains("出行"))
    }

    @Test fun recallByTagOnly() {
        val s = EpisodeStore(File.createTempFile("epi", ".json").also { it.delete() })
        s.add("chat", "用户说：帮我改一下 UI 的弹窗", listOf("UI", "弹窗"))
        s.add("chat", "用户说：今天中午吃什么", listOf("午饭"))
        val got = s.recall("", tags = listOf("弹窗"))
        assertEquals(1, got.size)
        assertEquals(listOf("UI", "弹窗"), got[0].tags.take(2))
        assertEquals("UI", s.topTags(1).firstOrNull()?.first?.let { if (it == "UI" || it == "弹窗") "UI" else it })
    }
}
