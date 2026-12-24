package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ThemesTest {
    @Test fun shareRoundTripWithoutPrivateImage() {
        val s = Themes.export("sakura", "image", "night")
        assertEquals(Themes.Parsed("sakura", "art", "night"), Themes.parse(s))
    }

    @Test fun unknownValuesFallBackToDefaults() {
        assertEquals(Themes.Parsed("violet", "art", "paper"), Themes.parse("FDS主题:{\"accent\":\"x\",\"bg\":\"image\",\"look\":\"y\"}"))
        assertNull(Themes.parse("随便一段字"))
    }
}
