package app.fds

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.fds.core.ai.Unified
import app.fds.core.kernel.grant.Grants
import app.fds.core.kernel.grant.Scope
import app.fds.tools.device.PySandbox
import app.fds.tools.device.PythonUndo
import app.fds.tools.files.FileOps
import app.fds.tools.files.FsGuard
import java.io.File
import java.util.UUID
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StorageDeviceTest {
    private fun isolated(test: (Context, File) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("app.fds.android.securitytest", base.packageName)
        val name = "storage-" + UUID.randomUUID()
        val root = File(base.cacheDir, name)
        check(root.mkdir())
        val ctx = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
            override fun getSharedPreferences(key: String, mode: Int) = base.getSharedPreferences(name, mode)
        }
        try { test(ctx, root) } finally { root.deleteRecursively(); base.deleteSharedPreferences(name) }
    }

    @Test fun phoneRouteCaptureUndoAndRedo() = isolated { c, root ->
        val id = Unified.route("file.write", buildJsonObject {
            put("path","手机:Download/check.txt"); put("content","new")
        })!!.first
        assertEquals("fs.write", id)
        val f = File(root,"check.txt").apply { writeText("old") }
        UndoLog.PhoneBatch(c, id).write(f) { f.writeText("new") }
        val e = UndoLog.load(c).single()
        assertTrue(e.existed)
        assertEquals(id, e.tool)
        assertEquals(0, FsGuard.recycleCount(c))
        assertEquals("old", File(root,"undo/${e.id}.bak").readText())
        UndoLog.undo(c,e.id)
        assertEquals("old", f.readText())
        UndoLog.undo(c,UndoLog.load(c).last().id)
        assertEquals("new", f.readText())
    }

    /** 在模拟器的真实存储上做：移动文件夹、覆盖文件，都能从同一份清单撤回。 */
    @Test fun phoneMovesAndEditsAreUndoneFromOneList() = isolated { c, _ ->
        android.os.ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("appops set --uid " + c.packageName + " MANAGE_EXTERNAL_STORAGE allow")).use { it.readBytes() }
        c.getSharedPreferences("fds_prefs", 0).edit().putString("files_mode", "all").commit()
        val top = File(FsGuard.root().canonicalFile, "Download/fds-" + UUID.randomUUID())
        try {
            check(File(top, "a").mkdirs()); val f = File(top, "a/x.txt").apply { writeText("old") }
            fun move(from: File, to: File) = app.fds.tools.files.FsMoveTool(c).execute(buildJsonObject { put("from", from.path); put("to", to.path) })
            move(File(top, "a"), File(top, "b/a"))
            assertFalse(f.exists()); val e = UndoLog.load(c).single(); assertEquals("移动/改名", UndoLog.verb(e))
            // 撤回后原处恢复，再撤回一次又移过去
            assertTrue(UndoLog.undo(c, e.id).startsWith("已移回")); assertEquals("old", f.readText())
            assertTrue(UndoLog.undo(c, UndoLog.load(c).last().id).startsWith("已移回")); assertFalse(f.exists())
            UndoLog.undo(c, UndoLog.load(c).last().id); assertEquals("old", f.readText())

            app.fds.core.kernel.fs.PhoneDirect.let { it.applyModel(c, it.preview(c, it.readSource(c, f.path), "new"), "fs.edit") { true } }
            assertEquals("new", f.readText()); val edit = UndoLog.load(c).last(); assertEquals("修改", UndoLog.verb(edit))
            assertTrue(UndoLog.undo(c, edit.id), f.readText() == "old"); assertTrue(UndoLog.load(c).single { it.id == edit.id }.undone)
            // 改完又被别人动过，就不能撤回，也不能说撤回了
            app.fds.core.kernel.fs.PhoneDirect.let { it.applyModel(c, it.preview(c, it.readSource(c, f.path), "third"), "fs.edit") { true } }
            f.writeText("mine"); val last = UndoLog.load(c).last { !it.undone && it.phone != null }
            assertTrue(UndoLog.undo(c, last.id).startsWith("未撤回")); assertEquals("mine", f.readText())
            // 原处又有了同名文件，不覆盖
            val y = File(top, "y.txt").apply { writeText("y") }; move(y, File(top, "z.txt")); y.writeText("other")
            assertTrue(UndoLog.undo(c, UndoLog.load(c).last().id).startsWith("未撤回")); assertEquals("other", y.readText())
        } finally { top.deleteRecursively() }
    }

    @Test fun exportUndoesNewAndExistingTogether() = isolated { c, root ->
        val batch = UndoLog.PhoneBatch(c,"ws.export")
        val a = File(root,"a").apply { writeText("old") }
        val b = File(root,"b")
        batch.write(a) { a.writeText("new") }
        batch.write(b) { b.writeText("created") }
        val entries = UndoLog.load(c)
        assertEquals(2,entries.size)
        assertEquals(entries.first().group,entries.last().group)
        UndoLog.undo(c, entries.last().id)
        assertEquals("old",a.readText())
        assertFalse(b.exists())
    }

    @Test fun manualSaveAndPolicySkipPreserveRecovery() = isolated { c, root ->
        val f = File(root,"manual").apply { writeText("old") }
        FileOps.saveText(c, f, "changed")
        UndoLog.setLimitMb(c,0)
        val g = File(root,"other").apply { writeText("another") }
        UndoLog.PhoneBatch(c,"fs.edit").write(g) { g.writeText("changed") }
        assertEquals(setOf("old","another"),FsGuard.recycleDir(c).listFiles()!!.map { it.readText() }.toSet())
        assertTrue(UndoLog.load(c).isEmpty())
    }

    @Test fun brokenIndexCannotAuthorizeOverwrite() = isolated { c, root ->
        val f = File(root,"text").apply { writeText("old") }
        val idx = File(root,"undo/index.json").apply { parentFile!!.mkdirs(); writeText("broken") }
        assertTrue(runCatching { UndoLog.PhoneBatch(c,"fs.write").write(f) { f.writeText("lost") } }.isFailure)
        assertEquals("broken",idx.readText())
        assertEquals("old",f.readText())
    }

    @Test fun interruptedPythonRetryPreservesManualEditAcrossProcessBoundary() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("app.fds.android.securitytest", ctx.packageName)
        // 只在系统隔离进程里跑 Python；没有隔离环境的旧系统不运行
        org.junit.Assume.assumeTrue(app.fds.core.isolation.PyBox.maybe)
        val ws = File(ctx.filesDir, "code_ws").canonicalFile
        val dir = File(ws, "retry-" + UUID.randomUUID())
        val task = checkNotNull(Grants.beginTask { Scope.of("file.read:*") })
        try {
            check(dir.mkdirs())
            val f = File(dir, "data.txt").apply { writeText("original") }
            val store = PythonUndo.store(ctx)
            // 持久化与 :py 中断相同的状态，不调用旧运行的 finishPython。
            val old = store.forPython("interrupted")
            old.beforeChange(task.taskId, "Python", f)
            f.writeText("partial")
            f.writeText("manual")
            val script = File(dir, "retry.py")
            script.writeText("with open('${dir.name}/data.txt', 'w') as out:\n    out.write('result')\n")
            val result = PySandbox.run(ctx, ws.path, "${dir.name}/retry.py", 90_000L)
            assertTrue(result.toString(), result.optBoolean("ok"))
            assertEquals("result", f.readText())
            assertTrue(runCatching { old.finishPython(task.taskId, setOf(f.path)) }.isFailure)
            val archived = store.tasks().single { t ->
                t.id != task.taskId && t.changes.any { it.path == f.path }
            }
            val backup = archived.changes.single()
            assertEquals("pending:interrupted", backup.post)
            assertEquals("original", store.objectFile(checkNotNull(backup.hash)).readText())
            store.undo(archived.id)
            assertEquals("result", f.readText())
            store.undo(task.taskId)
            assertEquals("manual", f.readText())
        } finally {
            Grants.endTask(task)
            dir.deleteRecursively()
        }
    }
}
