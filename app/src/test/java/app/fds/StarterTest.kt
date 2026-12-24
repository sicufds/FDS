package app.fds

import app.fds.tools.dev.Starter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StarterTest {
    @Test
    fun names() {
        assertEquals("my-app", Starter.safeName(" My App "))
        assertEquals("site_2", Starter.safeName("site_2"))
        assertNull(Starter.safeName(""))
        assertNull(Starter.safeName("-bad"))
        assertNull(Starter.safeName("中文"))
        assertNull(Starter.safeName("x.git"))
    }

    @Test
    fun dotFilesAreStoredWithDotPrefix() {
        assertEquals("dot-github/workflows/build.yml", Starter.storedPath(".github/workflows/build.yml"))
        assertEquals("dot-gitignore", Starter.storedPath(".gitignore"))
        assertEquals("app/src/main/AndroidManifest.xml", Starter.storedPath("app/src/main/AndroidManifest.xml"))
    }

    /** 每个起步文件都真的在 assets 里，而且名字不会被安卓打包悄悄丢掉（点开头的文件、下划线开头的文件夹）。 */
    @Test
    fun everyStarterFileIsReallyPackaged() {
        for (kind in listOf("android", "web")) {
            val base = java.io.File("src/main/assets/starters/$kind")
            val list = java.io.File(base, "files.txt").readLines().map { it.trim() }.filter { it.isNotEmpty() }
            org.junit.Assert.assertTrue(list.isNotEmpty())
            for (p in list) {
                val stored = Starter.storedPath(p)
                org.junit.Assert.assertTrue("$kind 缺 $stored", java.io.File(base, stored).isFile)
                val parts = stored.split('/')
                for ((i, seg) in parts.withIndex()) {
                    org.junit.Assert.assertFalse("$stored 会被打包丢掉", seg.startsWith("."))
                    if (i < parts.size - 1) org.junit.Assert.assertFalse("$stored 的文件夹会被打包丢掉", seg.startsWith("_"))
                }
            }
        }
    }

    @Test
    fun pagesAddress() {
        assertEquals("https://alice-dev.github.io/my-site/", Starter.pagesUrl("Alice-Dev", "my-site"))
    }
}
