package app.fds

import app.fds.webai.RecipeUpdater
import app.fds.webai.config.WebSiteConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeUpdaterTest {
    private val known = WebSiteConfig(id = "kimi", name = "Kimi", url = "https://www.kimi.com/")

    private fun json(id: String, url: String, quirk: String = "") =
        """{"id":"$id","name":"Kimi","url":"$url","input":"textarea","quirkJs":"$quirk"}"""

    @Test
    fun sameDomainChecks() {
        assertTrue(RecipeUpdater.sameDomain("https://www.kimi.com/", "https://kimi.com/chat"))
        assertFalse(RecipeUpdater.sameDomain("https://www.kimi.com/", "https://kimi.evil.com/"))
    }

    @Test
    fun acceptsSameSiteAndStripsScript() {
        val c = RecipeUpdater.accept(json("kimi", "https://kimi.com/", "alert(1)"), "kimi", known)
        assertNotNull(c)
        assertEquals("", c!!.quirkJs)
    }

    @Test
    fun refusesUnknownSiteWrongIdOrOtherDomain() {
        assertNull(RecipeUpdater.accept(json("kimi", "https://kimi.com/"), "kimi", null))
        assertNull(RecipeUpdater.accept(json("other", "https://kimi.com/"), "kimi", known))
        assertNull(RecipeUpdater.accept(json("kimi", "https://phish.example.net/"), "kimi", known))
        assertNull(RecipeUpdater.accept(json("kimi", "http://kimi.com/"), "kimi", known))
    }
}
