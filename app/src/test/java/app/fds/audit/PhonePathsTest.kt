package app.fds.audit

import app.fds.core.ai.Unified
import app.fds.core.kernel.fs.FsTx
import app.fds.tools.files.PhonePaths
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhonePathsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun legacyCollisionRequiresSeparateSelection() {
        val names = listOf("Download", "MyDocuments", " MyDocuments", "MyDocuments ")
        val old = setOf("Download", "MyDocuments")
        assertEquals(setOf("Download"), PhonePaths.allowed(old, names, false))
        assertEquals(old, PhonePaths.allowed(old, names, true))
        assertEquals(setOf(" MyDocuments"), PhonePaths.allowed(setOf(" MyDocuments"), names, true))
    }

    @Test fun newFileAndExistingFileUseTheSameExactScope() {
        val root = folder.root.canonicalFile
        val plain = folder.newFolder("Docs")
        folder.newFolder(" Docs")
        File(plain, "a").writeText("plain")
        for (rel in listOf("Docs/a", "/Docs/new", "/sdcard/Docs/a", "docs/new")) {
            assertTrue(rel, runCatching { PhonePaths.resolve(root, rel, "folders", setOf(" Docs")) }.isFailure)
        }
        val f = PhonePaths.resolve(root, " Docs/new ", "folders", setOf(" Docs"))
        assertEquals(File(root, " Docs/new "), f)
        assertTrue(runCatching { PhonePaths.resolve(root, " Docs/new ", "folders", emptySet()) }.isFailure)
    }

    @Test fun previewDeniesUnlistedFolderBeforeCheckingWhetherTargetExists() {
        val root = folder.root.canonicalFile
        val path = "Documents/forbidden-synthetic.txt"
        val target = File(root, path)
        repeat(2) { i ->
            if (i == 1) {
                target.parentFile!!.mkdirs()
                target.writeText("private")
            }
            val error = assertThrows(IllegalArgumentException::class.java) {
                PhonePaths.resolve(root, path, "folders", setOf("Download"))
            }
            // 当前 Python 桥只把 message 传给 FdsError，保持和设备端契约一致。
            assertTrue(error.message.orEmpty(), "不在你允许" in error.message.orEmpty())
        }
    }

    @Test fun phoneRouteAndManifestPreserveSpaces() {
        for (name in listOf(" Docs/a ", "Docs /a", " Docs /file.txt")) {
            val phone = Unified.locate("手机:" + name)
            assertEquals(Unified.Where.PHONE, phone.where)
            assertEquals("/storage/emulated/0/" + name, phone.path)
            assertEquals(name, FsTx.norm(phone.path))
            assertEquals(name, FsTx.norm(FsTx.norm(name)))
        }
    }

    @Test fun storageRootIsOnlyAvailableToFilteredListing() {
        val root = folder.root.canonicalFile
        for (alias in listOf("/", "/sdcard", root.path)) {
            assertTrue(runCatching { PhonePaths.resolve(root, alias, "folders", emptySet()) }.isFailure)
            assertEquals(root, PhonePaths.resolve(root, alias, "folders", emptySet(), allowRoot = true))
        }
    }

    @Test fun allFilesStillExcludesProtectedPathsAndLinks() {
        val root = folder.root.canonicalFile
        folder.newFolder("Docs")
        Files.createSymbolicLink(File(root, "Docs/link").toPath(), File(root, "other").toPath())
        for (p in listOf("Android/data", "android/x", " Android /x", ".hidden/x", "Docs/.secret",
            "Docs/../other", "Docs/link/x", "Docs//x", "/storage/emulated/10/Docs", "Docs/a\nb")) {
            assertTrue(p, runCatching { PhonePaths.resolve(root, p, "all", emptySet()) }.isFailure)
        }
        assertTrue(runCatching { PhonePaths.resolve(root, "Docs/a", "unknown", emptySet()) }.isFailure)
    }
}
