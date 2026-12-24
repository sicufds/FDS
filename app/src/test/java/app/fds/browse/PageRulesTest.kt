package app.fds.browse

import app.fds.browse.PageRules.Item
import app.fds.core.cage.Cls
import app.fds.core.cage.ToolEffects
import org.junit.Assert.*
import org.junit.Test

class PageRulesTest {
    private fun b(l: String, submit: Boolean = false) = Item("按钮", l, submit = submit)

    @Test fun someSitesAreNeverEntered() {
        for (h in listOf("chatgpt.com", "www.kimi.com", "www.alipay.com", "ebank.example.com", "pay.example.com", "accounts.google.com", "mybank.com.cn", "checkout.shop.com")) assertNotNull(h, PageRules.site(h))
        for (h in listOf("github.com", "x.com", "www.bilibili.com", "en.wikipedia.org", "display.com", "payroll-news.org", "riverbanks.org")) assertNull(h, PageRules.site(h))
    }
    @Test fun thePhoneAndItsNetworkStayOut() {
        for (h in listOf("localhost", "127.0.0.1", "10.0.0.2", "192.168.1.1", "172.20.0.1", "169.254.1.1", "[::1]", "router.lan", "2130706433", "0x7f000001", "", "0.0.0.0")) assertTrue(h, PageRules.inside(h))
        for (h in listOf("8.8.8.8", "example.com", "172.32.0.1", "10.example.com")) assertFalse(h, PageRules.inside(h))
    }
    @Test fun socialSitesAreForLookingOnly() {
        for (l in listOf("发送", "点赞", "12 Likes. Like", "Repost", "关注", "Post", "")) assertNotNull(l, PageRules.click("x.com", b(l)))
        assertNotNull(PageRules.click("www.bilibili.com", b("去", submit = true))); assertNull(PageRules.click("www.bilibili.com", b("搜索", submit = true)))
        assertNull(PageRules.click("x.com", b("显示更多"))); assertNull("链接只是换页", PageRules.click("x.com", Item("链接", "Posts", to = "/a/status/1")))
        assertNotNull("网页自己拼的链接算按钮", PageRules.click("x.com", Item("链接", "关注", to = "javascript:void(0)")))
        assertNotNull(PageRules.type("x.com", Item("输入框", "有什么新鲜事"))); assertNull(PageRules.type("x.com", Item("输入框", "搜索", search = true)))
        assertNotNull(PageRules.enter("x.com", Item("输入框", "有什么新鲜事"))); assertNull(PageRules.enter("x.com", Item("输入框", "搜索", search = true)))
        assertNull(PageRules.click("github.com", b("Comment"))); assertNull(PageRules.type("github.com", Item("输入框", "Leave a comment")))
    }
    @Test fun moneyAndSecretsAreForTheUser() {
        for (l in listOf("立即支付", "Place order", "提交订单", "Buy now")) assertNotNull(l, PageRules.click("shop.example.com", b(l)))
        assertNotNull(PageRules.type("github.com", Item("输入框", "Password", secret = true))); assertNotNull(PageRules.enter("github.com", Item("输入框", "Password", secret = true)))
        assertNotNull(PageRules.click("github.com", Item("选文件", "Upload"))); assertNull(PageRules.click("github.com", b("Display payload")))
    }
    @Test fun lookingCountsAsUsingTheAccount() {
        for (id in listOf("open", "read", "shot", "click", "type", "go")) ToolEffects.of("browser.$id") { "" }!!.let { assertEquals(setOf(Cls.E1, Cls.E2), it.classes); assertTrue(it.userAccount) }
        assertEquals(setOf(Cls.A), ToolEffects.of("browser.close") { "" }!!.classes)
    }
    @Test fun addressesGetTheirMissingPart() {
        assertEquals("https://github.com/a", BrowserTool.address("github.com/a")); assertEquals("http://a.com", BrowserTool.address(" http://a.com ")); assertEquals("https://a.com:8443/x", BrowserTool.address("a.com:8443/x")); assertEquals("javascript:alert(1)", BrowserTool.address("javascript:alert(1)"))
    }
}
