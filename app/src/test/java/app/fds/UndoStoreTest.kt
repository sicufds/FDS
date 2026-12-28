package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class UndoStoreTest {
    private fun tmp(): File = Files.createTempDirectory("undo2").toFile()

    @Test fun onlyChangedFileIsBackedUpOncePerTask() {
        val ws = tmp(); val store = UndoStore(tmp())
        val big = File(ws, "big.rwmod").apply { writeBytes(ByteArray(50_000)) }
        val small = File(ws, "a.txt").apply { writeText("v1") }
        store.beforeChange("t1", "任务", small)
        small.writeText("v2")
        store.beforeChange("t1", "任务", small)   // 同一任务第二次：不再备份
        assertEquals(2L, store.usedBytes())          // 大文件没动，不占空间
        assertTrue(big.isFile)
        store.undo("t1")
        assertEquals("v1", small.readText())
    }

    @Test fun sameContentStoredOnce() {
        val ws = tmp(); val store = UndoStore(tmp())
        val a = File(ws, "a").apply { writeText("same") }
        val b = File(ws, "b").apply { writeText("same") }
        store.beforeChange("t1", "", a); store.beforeChange("t2", "", b)
        assertEquals(4L, store.usedBytes())
    }

    @Test fun newFileIsDeletedOnUndo() {
        val ws = tmp(); val store = UndoStore(tmp())
        val n = File(ws, "new.txt")
        store.beforeChange("t1", "", n)
        n.writeText("x")
        store.undo("t1")
        assertFalse(n.exists())
    }

    @Test fun capDropsOldestTaskButKeepsCurrent() {
        val ws = tmp(); val store = UndoStore(tmp())
        store.beforeChange("old", "", File(ws, "o").apply { writeBytes(ByteArray(600)) }, now = 1)
        store.beforeChange("cur", "", File(ws, "c").apply { writeBytes(ByteArray(601)) }, now = 2)
        store.enforce(cap = 700, keep = setOf("cur"))
        assertEquals(listOf("cur"), store.tasks().map { it.id })
        assertEquals(601L, store.usedBytes())
    }

    @Test fun interruptedCreateThenExternalEditIsNotDeletedByRetryUndo() {
        val root = tmp()
        val store = UndoStore(root)
        val f = File(tmp(), "data")
        val old = store.forPython("old")
        old.beforeChange("fixed", "first", f)
        f.writeText("interrupted")
        f.writeText("manual")
        val next = UndoStore(root).forPython("next")
        next.beforeChange("fixed", "retry", f)
        f.writeText("result")
        assertTrue(runCatching { old.finishPython("fixed", setOf(f.path)) }.isFailure)
        next.finishPython("fixed", setOf(f.path))
        store.undo("fixed")
        assertTrue(f.exists())
        assertEquals("manual", f.readText())
    }

    @Test fun reusedUndoneIdGetsFreshGroupAndExistingPostStillProtectsEdits() {
        val store = UndoStore(tmp())
        val f = File(tmp(), "a").apply { writeText("old") }
        val first = store.forPython("1")
        first.beforeChange("fixed", "old title", f, 1)
        f.writeText("first")
        first.finishPython("fixed", setOf(f.path))
        store.undo("fixed")
        f.writeText("manual")
        val next = store.forPython("2")
        next.beforeChange("fixed", "new title", f, 20)
        val task = store.tasks().single { it.id == "fixed" }
        assertEquals(20L, task.time)
        assertEquals("new title", task.title)
        assertFalse(task.undone)
        f.writeText("second")
        next.finishPython("fixed", setOf(f.path))
        f.writeText("later")
        assertTrue(runCatching { store.forPython("3").beforeChange("fixed", "third", f) }.isFailure)
        store.undo("fixed")
        assertEquals("later", f.readText())
        f.writeText("second")
        store.undo("fixed")
        assertEquals("manual", f.readText())
    }

    @Test fun pythonUndoUnderAliasedFilesDirRejectsOnlyActualObjectLinks() {
        val dir = tmp().canonicalFile
        val real = File(dir, "user0").apply { mkdir() }
        val alias = Files.createSymbolicLink(File(dir, "data").toPath(), real.toPath()).toFile()
        try {
            val root = File(alias, "files/undo")
            val f = File(real, "note").apply { writeText("original") }
            val writer = UndoStore(root).forPython("run")
            writer.beforeChange("t", "Python", f)
            f.writeText("modified")
            writer.finishPython("t", setOf(f.path))
            val store = UndoStore(root)
            val hash = checkNotNull(store.tasks().single().changes.single().hash)
            val obj = store.objectFile(hash)
            assertFalse(obj.absoluteFile == obj.canonicalFile)
            val saved = File(real, "saved")
            assertTrue(obj.renameTo(saved))
            Files.createSymbolicLink(obj.toPath(), saved.toPath())
            store.undo("t")
            assertEquals("modified", f.readText())
            assertFalse(store.tasks().single().undone)
            Files.delete(obj.toPath())
            assertTrue(saved.renameTo(obj))
            store.undo("t")
            assertEquals("original", f.readText())
            assertTrue(store.tasks().single { it.id == "t" }.undone)
        } finally {
            Files.deleteIfExists(alias.toPath())
            dir.deleteRecursively()
        }
    }

    @Test fun redirectedObjectsDirectoryCannotBeUsedForCleanup() {
        val dir = tmp().canonicalFile
        val store = UndoStore(dir)
        val objects = File(dir, "objects")
        val unrelated = File(dir, "unrelated").apply { mkdir() }
        val keep = File(unrelated, "keep").apply { writeText("intact") }
        assertTrue(objects.delete())
        Files.createSymbolicLink(objects.toPath(), unrelated.toPath())
        try {
            val result = runCatching { store.enforce(0L) }
            assertTrue(keep.isFile)
            assertEquals("intact", keep.readText())
            assertTrue(result.isFailure)
        } finally {
            Files.deleteIfExists(objects.toPath())
            dir.deleteRecursively()
        }
    }

    /** 三个文件都由一次 Python 运行改过。 */
    private fun ran(store: UndoStore, id: String, files: List<File>, text: String) {
        val run = store.forPython(java.util.UUID.randomUUID().toString())
        files.forEach { run.beforeChange(id, "Python", it) }; files.forEach { it.writeText(text) }
        run.finishPython(id, files.map { it.path }.toSet())
    }

    @Test fun oneFileThenTheWholeTask() {
        val ws = tmp().canonicalFile; val store = UndoStore(tmp())
        val a = File(ws, "a").apply { writeText("a0") }; val b = File(ws, "b").apply { writeText("b0") }
        ran(store, "t", listOf(a, b), "new")
        store.undo("t", a.path); assertEquals("a0", a.readText()); assertEquals("new", b.readText())
        assertFalse(store.tasks().single { it.id == "t" }.undone)
        assertEquals("这个文件已经撤回过了", store.undo("t", a.path))
        store.undo("t"); assertEquals("b0", b.readText()); assertTrue(store.tasks().single { it.id == "t" }.undone)
    }

    @Test fun undoCanBeUndone() {
        val ws = tmp().canonicalFile; val store = UndoStore(tmp())
        val a = File(ws, "a").apply { writeText("old") }; val made = File(ws, "made")
        ran(store, "t", listOf(a, made), "new")
        store.undo("t"); assertEquals("old", a.readText()); assertFalse(made.exists())
        val again = store.tasks().single { it.id.startsWith(UndoStore.UNDO) }
        store.undo(again.id); assertEquals("new", a.readText()); assertEquals("new", made.readText())
    }

    @Test fun editedLaterStillRefused() {
        val ws = tmp().canonicalFile; val store = UndoStore(tmp()); val a = File(ws, "a").apply { writeText("old") }
        ran(store, "t", listOf(a), "new"); a.writeText("mine")
        store.undo("t"); assertEquals("mine", a.readText()); assertEquals(1, store.tasks().size)
    }

    @Test fun backsUpAgainAfterClearing() {
        val ws = tmp().canonicalFile; val dir = tmp(); val store = UndoStore(dir); val a = File(ws, "a").apply { writeText("old") }
        ran(store, "t", listOf(a), "new"); assertTrue(store.clear() > 0); assertTrue(store.tasks().isEmpty())
        ran(store, "t2", listOf(a), "newer"); store.undo("t2"); assertEquals("new", a.readText())
        // 整个文件夹被别的办法删掉也一样
        dir.deleteRecursively(); ran(store, "t3", listOf(a), "x"); store.undo("t3"); assertEquals("new", a.readText())
    }

    @Test fun aFileUndoneAloneIsRecordedAfreshWhenChangedAgain() {
        val ws = tmp().canonicalFile; val store = UndoStore(tmp()); val a = File(ws, "a").apply { writeText("old") }; val b = File(ws, "b").apply { writeText("b") }
        ran(store, "t", listOf(a, b), "new"); store.undo("t", a.path); a.writeText("mine")
        ran(store, "t", listOf(a), "again"); store.undo("t", a.path); assertEquals("mine", a.readText())
    }

    @Test fun pythonPartOfATask() {
        fun t(id: String, time: Long, by: String?, back: Boolean = false, remote: Boolean = false) = UndoStore.Task(id, time, "", mutableListOf(UndoStore.Change("/w/$id", "h", 1, back = back)), remote = remote, by = by)
        val all = listOf(t("in", 50, "local:a"), t("early", 5, "local:a"), t("other", 50, "local:b"), t("done", 50, "local:a", back = true), t("far", 50, "local:a", remote = true), t(UndoStore.UNDO + "1", 50, "local:a"), t("phone:x", 50, "local:a"), t("_run.py", 50, "local:a"))
        assertEquals(listOf("/w/in"), UndoLog.pythonOf(all, 10, "local:a").map { it.path })
    }
}
