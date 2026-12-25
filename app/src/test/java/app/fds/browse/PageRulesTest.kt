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
        assertEquals(setOf(Cls.E1, Cls.E2, Cls.D2), ToolEffects.of("browser.upload") { "" }!!.classes); assertEquals(setOf(Cls.E1, Cls.D2), ToolEffects.of("browser.download") { "" }!!.classes)
        for (id in listOf("browser.upload", "browser.download")) assertTrue(id, id in app.fds.relay.Remember.ONCE)
        assertEquals(setOf(Cls.A), ToolEffects.of("browser.close") { "" }!!.classes)
    }
    @Test fun filesGoOnlyWhereTheyMay() {
        val f = Item("选文件", "Upload"); assertNull(PageRules.upload("github.com", f)); assertNull(PageRules.upload("github.com", b("上传附件"))); assertNotNull(PageRules.upload("x.com", f)); assertNotNull(PageRules.upload("mail.google.com", f)); assertNotNull(PageRules.upload("shop.example.com", b("立即支付")))
        assertEquals("a_b_c.pdf", PageFiles.clean("a/b\\c.pdf")); assertEquals("_etc_passwd", PageFiles.clean("../etc/passwd").trimStart('_', '.').let { "_$it" }); assertFalse(PageFiles.clean("..hidden").startsWith(".")); assertEquals("download.bin", PageFiles.clean("  "))
        PageFiles.clean("长".repeat(300) + ".tar.gz").let { assertEquals(100, it.length); assertTrue(it.endsWith(".gz")) }
    }
    @Test fun addressesGetTheirMissingPart() {
        assertEquals("https://github.com/a", BrowserTool.address("github.com/a")); assertEquals("http://a.com", BrowserTool.address(" http://a.com ")); assertEquals("https://a.com:8443/x", BrowserTool.address("a.com:8443/x")); assertEquals("javascript:alert(1)", BrowserTool.address("javascript:alert(1)"))
    }
    @Test fun onlyWhatChangedIsSaid() {
        assertTrue("和刚才一样" in PageText.changes(emptyList(), emptyList()))
        val t = PageText.changes(listOf("登录成功", "[22] 按钮「退出」"), List(9) { "旧$it" }); assertTrue(t, "新出现：\n登录成功\n[22] 按钮「退出」" in t && "不见了：\n旧0" in t && "一共 9 行" in t && "旧7" !in t)
        PageText.changes(List(500) { "一行很长的字".repeat(5) }, emptyList()).let { assertTrue(it.length < 4_200); assertTrue("还有" in it) }
    }
    @Test fun aBoxFromAnotherSite() {
        assertNotNull(PageRules.frame("js.stripe.com")); assertNotNull(PageRules.frame("newassets.hcaptcha.com")); assertNotNull(PageRules.frame("www.google.com", "https://www.google.com/recaptcha/api2/anchor")); assertNull(PageRules.frame("www.google.com", "https://www.google.com/maps/embed")); assertNull(PageRules.frame("xui.ptlogin2.qq.com"))
        assertTrue(PageRules.ad(listOf("x.safeframe.googlesyndication.com"))); assertFalse(PageRules.ad(listOf("example.com")))
        val m = Seen.MARK; val box = Seen(listOf("〔嵌着的 b.com〕", "[10001] 按钮「好」", "〔b.com 到这里〕"), mapOf(10001 to "按钮「好」"), listOf("[10001] 按钮「好」"), listOf("[10001] 按钮「行」"))
        val page = Seen(listOf("前", m + "f1", m + "f2", "后"), mapOf(1 to "链接「a」"), listOf("后"), emptyList())
        page.with(mapOf("f1" to box)).let { assertEquals("前\n〔嵌着的 b.com〕\n[10001] 按钮「好」\n〔b.com 到这里〕\n后", it.lines.joinToString("\n")); assertEquals(setOf(1, 10001), it.names.keys); assertEquals(listOf("后", "[10001] 按钮「好」"), it.added); assertEquals(listOf("[10001] 按钮「行」"), it.gone) }
        // 刚出现的框，整块都是新的；换得太多就整页重看
        assertEquals(box.lines, Seen(listOf(m + "f1"), emptyMap(), listOf(m + "f1"), emptyList()).with(mapOf("f1" to box)).added); assertNull(Seen(listOf(m + "f1"), emptyMap(), null, null).with(mapOf("f1" to box)).added)
    }
    @Test fun aFileThePageMadeItself() { val o = PageFiles.made("../a:b.csv", "text/csv;charset=utf-8", 7, "https://x.example.com/p"); assertTrue(o.made); assertEquals("x.example.com".takeIf { o.host.isNotEmpty() }.orEmpty(), o.host); assertTrue(o.name, o.name.endsWith(".csv") && '/' !in o.name && ':' !in o.name) }
    @Test fun lookingForOneThing() {
        val page = (1..50).joinToString("\n") { "行$it" } + "\n[3] 按钮「登录」\n尾\nLOGIN 登录 帮助"
        assertEquals("「登录」有 2 处：\n行50\n[3] 按钮「登录」\n尾\nLOGIN 登录 帮助", PageText.find(page, "登录")); assertEquals("「行10」有 1 处：\n行9\n行10\n行11", PageText.find(page, "行10"))
        assertTrue("login" , "有 1 处" in PageText.find(page, "login")); assertTrue("没有「注册」" in PageText.find(page, "注册")); assertTrue(PageText.find("a\n".repeat(9_000), "a").length < 4_200)
    }
}
