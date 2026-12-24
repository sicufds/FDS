package app.fds.core.isolation

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.core.kernel.fs.FsProgram
import app.fds.tools.files.FsGuard
import java.io.File
import java.util.UUID
import org.junit.Assert.*
import org.junit.After
import org.junit.Test
import app.fds.core.kernel.grant.Grants
import app.fds.core.kernel.grant.Scope
import app.fds.core.kernel.grant.TaskHandle
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FsProgramIsolationTest {
    @org.junit.Before fun enableFixtureConsent() {
        val store = Grants.store
        store.revokePreview()
        check(store.allowPreview(store.previewConsent()))
    }
    @org.junit.After fun clearFixtureConsent() { Grants.store.revokePreview() }

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    // §9：只用明确的测试租约（预演用途 + Download 的读取与交付），每个测试结束都收回
    private var handle: TaskHandle? = null
    private fun lease(vararg keys: String): TaskHandle =
        requireNotNull(Grants.beginTask { Scope(keys.toSet()) }).also { handle = it }
    private fun program(h: TaskHandle = lease("script.preview:python-worker", "file.read:Download", "file.preview.python:Download")) =
        FsProgram(context, h)
    @After fun endLease() { Grants.endTask(handle); handle = null }

    @Test fun previewRefusedWithoutHandleOrAfterStop() {
        assertNotNull(FsProgram(context).dryRun("print(1)") { false }.error.ifEmpty { null })
        val h = lease("script.preview:python-worker", "file.read:Download", "file.preview.python:Download")
        Grants.endTask(h)
        val r = FsProgram(context, h).dryRun("print(1)") { false }
        assertNull(r.manifest)
        assertFalse(r.output.contains("1"))
    }

    @Test fun plainReadGrantDoesNotDeliverToWorker() {
        // 有普通读取、有预演用途，但没有“交给预演”的授权 → 拿不到任何文件元数据
        val h = lease("script.preview:python-worker", "file.read:Download")
        val r = FsProgram(context, h).dryRun("""
            import fds
            try:
                fds.call("__fs_stat", path="Download")
                raise AssertionError("delivered without preview grant")
            except fds.FdsError as e:
                print("refused")
        """.trimIndent()) { false }
        assertTrue(r.output + r.error, r.output.contains("refused") || r.error.isNotEmpty())
        assertFalse(r.output.contains("delivered"))
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command)
        ).bufferedReader().use { it.readText() }

    @Test fun folderPermissionDoesNotCrossWhitespaceOrFollowMissingNames() {
        assertEquals("app.fds.android.securitytest", context.packageName)
        if (!FsGuard.hasAllFilesPermission())
            shell("appops set --uid app.fds.android.securitytest MANAGE_EXTERNAL_STORAGE allow")
        assertTrue(FsGuard.hasAllFilesPermission())
        val prefs = FsGuard.prefs(context)
        val oldMode = prefs.getString("files_mode", null)
        val oldFolders = prefs.getStringSet("files_dirs", null)?.toSet()
        val oldExact = prefs.all["files_dirs_exact"] as? Boolean
        val dir = File(FsGuard.root(), "Download")
        val f = File(dir, "fds-scope-" + UUID.randomUUID() + ".txt")
        try {
            assertTrue(dir.isDirectory || dir.mkdirs())
            assertTrue(f.createNewFile())
            assertTrue(prefs.edit().putString("files_mode", "folders")
                .putBoolean("files_dirs_exact", true).putStringSet("files_dirs", setOf("Download")).commit())
            assertEquals(f.canonicalFile, FsGuard.resolve(context, "Download/" + f.name))
            for (p in listOf("/ Download/" + f.name, "/Download /new.txt", "Download/.private/note")) {
                assertTrue(p, runCatching { FsGuard.resolve(context, p) }.isFailure)
            }
            assertTrue(prefs.edit().putStringSet("files_dirs", emptySet()).commit())
            assertTrue(runCatching { FsGuard.resolve(context, "Download/" + f.name) }.isFailure)
        } finally {
            f.delete()
            val edit = prefs.edit().putString("files_mode", oldMode).putStringSet("files_dirs", oldFolders)
            if (oldExact == null) edit.remove("files_dirs_exact") else edit.putBoolean("files_dirs_exact", oldExact)
            edit.commit()
        }
    }

    @Test fun existingFileProgramReadsAndProposesButNeverCommits() {
        assertEquals("app.fds.android.securitytest", context.packageName)
        val prefs = FsGuard.prefs(context)
        val oldMode = prefs.getString("files_mode", null)
        val oldFolders = prefs.getStringSet("files_dirs", null)?.toSet()
        val hadPermission = FsGuard.hasAllFilesPermission()
        val folder = File(FsGuard.root(), "Download")
        val prefix = "fds-preview-" + UUID.randomUUID().toString()
        val input = File(folder, "$prefix-input.txt")
        val output = File(folder, "$prefix-output.txt")
        try {
            // Only the disposable emulator test package, never the user's APK.
            if (!hadPermission)
                shell("appops set --uid app.fds.android.securitytest MANAGE_EXTERNAL_STORAGE allow")
            assertTrue(FsGuard.hasAllFilesPermission())
            assertTrue(prefs.edit().putString("files_mode", "folders")
                .putStringSet("files_dirs", setOf("Download")).commit())
            assertTrue(folder.isDirectory || folder.mkdirs())
            assertTrue(input.createNewFile())
            input.writeText("synthetic preview data")
            assertFalse(output.exists())

            val code = """
                from phone import files
                import fds
                try:
                    fds.call("__fs_stat", path="Documents/forbidden-synthetic.txt")
                    raise AssertionError("scope bypass")
                except fds.FdsError as e:
                    assert "不在你允许" in str(e)
                text = files.path("Download/${input.name}").read_text()
                files.write_text("Download/${output.name}", text.upper())
                print("preview-only")
            """.trimIndent()
            val preview = program().dryRun(code) { false }
            assertEquals(preview.error, "", preview.error)
            assertTrue(preview.problems.toString(), preview.problems.isEmpty())
            assertTrue(preview.output.contains("preview-only"))
            val manifest = requireNotNull(preview.manifest)
            assertEquals(1, manifest.ops.size)
            assertEquals("write_text", manifest.ops[0].op)
            assertEquals("Download/${output.name}", manifest.ops[0].path)
            assertEquals("SYNTHETIC PREVIEW DATA", manifest.ops[0].text)
            assertEquals("synthetic preview data", input.readText())
            assertFalse("preview must not commit", output.exists())
        } finally {
            input.delete()
            // Output should not exist; only clean this unique synthetic test target.
            output.delete()
            val edit = prefs.edit()
            if (oldMode == null) edit.remove("files_mode") else edit.putString("files_mode", oldMode)
            if (oldFolders == null) edit.remove("files_dirs") else edit.putStringSet("files_dirs", oldFolders)
            edit.commit()
            // Resetting this app-op during instrumentation can kill the target process.
            // This test runs only on the disposable security emulator; teardown removes its APK/data.
            // Do not change any permission on the production package.
        }
    }

    @Test fun existingFileProgramCannotCallDeviceToolsOrStartWhenCancelled() {
        assertEquals("app.fds.android.securitytest", context.packageName)
        val program = program()
        val denied = program.dryRun("import fds\nfds.call('screen.read')") { false }
        assertNull(denied.manifest)
        assertTrue(denied.error, denied.error.contains("预演能力不可用"))
        val fresh = program.dryRun("print('fresh interpreter')") { false }
        assertEquals("", fresh.error)
        assertTrue(fresh.output.contains("fresh interpreter"))
        assertTrue(requireNotNull(fresh.manifest).ops.isEmpty())
        val cancelled = program.dryRun("print('never started')") { true }
        assertNull(cancelled.manifest)
        assertTrue(cancelled.error.isNotBlank())
        assertFalse(cancelled.output.contains("never started"))
    }
}
