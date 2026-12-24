package app.fds

import app.fds.webai.config.WebSiteConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WebSiteConfigTest {
    @Test
    fun parsesRecipeAndAppliesDefaults() {
        val c = WebSiteConfig.fromJson("""{"id":"deepseek","name":"DeepSeek","url":"https://chat.deepseek.com/","reply":".ds-markdown"}""")
        assertNotNull(c)
        assertEquals(".ds-markdown", c!!.reply)
        assertEquals(4, c.stableSeconds)
        assertEquals("https://chat.deepseek.com/", c.startUrl())
    }

    @Test
    fun rejectsUnsafeOrBrokenRecipes() {
        assertNull(WebSiteConfig.fromJson("not json"))
        assertNull(WebSiteConfig.fromJson("""{"id":"x","url":"http://insecure.example/"}"""))
        assertNull(WebSiteConfig.fromJson("""{"id":"Bad Id!","url":"https://a.example/"}"""))
    }

    @Test
    fun clampsStableSecondsAndKeepsOnlyHttpsNewChatUrl() {
        val c = WebSiteConfig.fromJson("""{"id":"a","url":"https://a.example/","stableSeconds":999,"newChatUrl":"javascript:alert(1)"}""")!!
        assertEquals(30, c.stableSeconds)
        assertEquals("https://a.example/", c.startUrl())
    }

    @Test
    fun scriptJsonCarriesSelectors() {
        val c = WebSiteConfig.fromJson("""{"id":"a","url":"https://a.example/","input":"textarea","reply":".r"}""")!!
        assert(c.toScriptJson().contains("\"input\":\"textarea\""))
    }
}
