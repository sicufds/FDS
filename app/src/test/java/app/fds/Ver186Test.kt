package app.fds

import app.fds.tools.device.ChatSend
import app.fds.tools.device.SocialLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver186Test {
    @Test
    fun readsQqNotifications() {
        assertEquals(Triple("阿林", "阿林", "晚上一起看吗"), ChatInbox.parse("阿林", "晚上一起看吗"))
        assertEquals(Triple("历史迷群", "小吴", "南北朝谁最强"), ChatInbox.parse("历史迷群", "小吴: 南北朝谁最强"))
        assertEquals(Triple("历史迷群", "小吴", "在吗"), ChatInbox.parse("历史迷群 (3条新消息)", "[3条] 小吴：在吗"))
        assertNull(ChatInbox.parse("QQ", "有 3 个联系人给你发来 5 条新消息"))
        assertNull(ChatInbox.parse("", "x"))
        assertEquals("****", ChatInbox.mask("12345678"))
        assertTrue(ChatInbox.mask("你的验证码是 1234").contains("已隐藏"))
    }

    @Test
    fun inboxMergesAndFinds() {
        val a = ChatInbox.Msg("com.tencent.mobileqq", true, "阿林", "阿林", "在吗", 1000L)
        val (l1, ok1) = ChatInbox.merge(emptyList(), a)
        assertTrue(ok1)
        val (l2, ok2) = ChatInbox.merge(l1, ChatInbox.Msg("com.tencent.mobileqq", true, "阿林", "阿林", "在吗", 2000L))
        assertFalse(ok2)
        assertEquals(1, l2.size)
        val g = ChatInbox.Msg("com.tencent.mobileqq", true, "历史迷群", "小吴", "南北朝", 3000L)
        val l3 = ChatInbox.merge(l2, g).first + ChatInbox.Msg("com.tencent.mobileqq", true, "阿林", ChatInbox.ME, "在", 4000L)
        assertEquals("阿林", ChatInbox.find(l3, "阿林")!!.chat)
        assertEquals("历史迷群", ChatInbox.find(l3, "历史")!!.chat)
        assertEquals("历史迷群", ChatInbox.find(l3, "")!!.chat)
        assertNull(ChatInbox.find(l3, "不存在"))
        assertTrue(a.chatKey.contains("#twin"))
        assertTrue(ChatInbox.line(g, 3000L + 5 * 60_000L).contains("5 分钟前"))
    }

    @Test
    fun replyChecksTheRightChat() {
        assertTrue(ChatSend.titleMatches(listOf("返回", "历史迷群(23)"), "历史迷群"))
        assertTrue(ChatSend.titleMatches(listOf("阿林"), "阿林"))
        assertFalse(ChatSend.titleMatches(listOf("小吴", "发送"), "阿林"))
    }

}
