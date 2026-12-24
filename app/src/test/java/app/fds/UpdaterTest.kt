package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdaterTest {
    private fun info(v: String) = Updater.Info(v, "", "https://example.invalid/$v.apk")

    /** 早先查到旧版本之后又发了新版：点下载时必须拿新的。 */
    @Test fun downloadPicksTheNewestKnownRelease() {
        assertEquals("1.9.278", Updater.newest(info("1.9.276"), info("1.9.278")).version)
        assertEquals("1.9.278", Updater.newest(info("1.9.278"), info("1.9.276")).version)
        assertEquals("1.9.276", Updater.newest(info("1.9.276"), null).version)
        assertEquals("1.9.276", Updater.newest(info("1.9.276"), info("1.9.276")).version)
    }

    @Test fun redirectOnlyAcceptsOurOwnReleaseTag() {
        val base = "https://github.com/sicufds/fds-releases/releases"
        assertEquals("1.9.279", Updater.versionFromTagUrl("$base/tag/v1.9.279", base))
        for (bad in listOf(null, "$base/tag/llm-1.0.2", "https://github.com/login", "https://evil.example/releases/tag/v9.9.9", "$base/tag/v1.9.279/../x"))
            org.junit.Assert.assertNull(Updater.versionFromTagUrl(bad, base))
    }

    @Test fun versionsCompareByNumberNotText() {
        assertTrue(Updater.isNewer("v1.9.278", "1.9.99"))
        assertTrue(Updater.isNewer("1.10", "1.9.278"))
        assertFalse(Updater.isNewer("1.9.278", "1.9.278"))
        assertFalse(Updater.isNewer("1.9.276", "1.9.278"))
    }
}
