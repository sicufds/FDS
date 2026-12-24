package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver183Test {
    private fun acc() = AiAccounts.Account("tv.danmaku.bili", true, "哔哩哔哩", nick = "小月", bio = "爱看历史视频的 AI",
        voice = "温和、爱追问", topics = "历史、天文", avoid = "饭圈", canFollow = false, postsPerDay = 2)

    @Test
    fun profileSurvivesJson() {
        val a = acc()
        AiAccounts.notePerson(a, "阿林", "聊了南北朝", "友善", 5L)
        a.mood = "有点兴奋"
        val back = AiAccounts.parse(AiAccounts.toJson(listOf(a))).single()
        assertEquals("小月", back.nick)
        assertTrue(back.twin)
        assertFalse(back.canFollow)
        assertEquals(2, back.postsPerDay)
        assertEquals("阿林", back.people.single().name)
        assertEquals("有点兴奋", back.mood)
        assertEquals("哔哩哔哩（分身） · 小月", back.title)
        assertTrue(AiAccounts.parse("oops").isEmpty())
    }

    @Test
    fun peopleStayFreshAndCapped() {
        val a = acc()
        for (i in 0 until 40) AiAccounts.notePerson(a, "人$i", "聊过", "", i.toLong())
        assertEquals(AiAccounts.MAX_PEOPLE, a.people.size)
        assertEquals("人39", a.people.first().name)
        AiAccounts.notePerson(a, "人20", "", "冷淡", 99L)
        assertEquals("人20", a.people.first().name)
        assertEquals("聊过", a.people.first().note)
        assertEquals("冷淡", a.people.first().vibe)
    }

    @Test
    fun permissionsAndKinds() {
        assertEquals("post", AiAccounts.kindOf("发布"))
        assertEquals("follow", AiAccounts.kindOf("+ 关注"))
        assertEquals("like", AiAccounts.kindOf("点赞"))
        assertEquals("comment", AiAccounts.kindOf("发送"))
        assertEquals("other", AiAccounts.kindOf("收藏"))
        val a = acc()
        assertNull(AiAccounts.deny(a, "post", 1))
        assertTrue(AiAccounts.deny(a, "post", 2)!!.contains("发完了"))
        assertTrue(AiAccounts.deny(a, "follow", 0)!!.contains("不让关注"))
        assertNull(AiAccounts.deny(a, "like", 0))
        assertNull(AiAccounts.deny(null, "post", 9))
    }

}
