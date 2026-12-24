package app.fds

import app.fds.tools.device.BiliText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BiliTextTest {
    @Test fun findsBv() {
        assertEquals("BV1kK4y1Y7Zq", BiliText.bvid("https://www.bilibili.com/video/BV1kK4y1Y7Zq/?spm=1"))
        assertEquals("BV1kK4y1Y7Zq", BiliText.bvid("【标题】 https://b23.tv/x BV1kK4y1Y7Zq"))
        assertNull(BiliText.bvid("https://b23.tv/abc123"))
    }

    @Test fun readsDanmakuInTimeOrder() {
        val xml = "<i><d p=\"75.5,1,25,16777215,0,0,0,0\">这里笑死我了哈哈</d>" +
            "<d p=\"3.0,1,25,16777215\">前排&amp;打卡</d><d p=\"10\"></d></i>"
        val dm = BiliText.danmaku(xml)
        assertEquals(2, dm.size)
        assertEquals("前排&打卡", dm[0].second)
        assertEquals("01:15", BiliText.mmss(dm[1].first))
    }

    @Test fun sampleKeepsTopAndTimeline() {
        val dm = (1..5).map { it.toDouble() to "哈哈哈哈" } + listOf(100.0 to "这个转折太离谱了")
        val s = BiliText.sample(dm)
        assertTrue(s.contains("哈哈哈哈×5"))
        assertTrue(s.contains("[01:40] 这个转折太离谱了"))
    }

    @Test fun subtitleIsShortAndTimed() {
        val lines = (0 until 200).map { it * 5.0 to "第${it}句话" }
        val s = BiliText.subtitle(lines, 300)
        assertTrue(s.startsWith("[00:00] 第0句话"))
        assertTrue(s.contains("[00:30]"))
        assertTrue(s.length < 360)
    }
}
