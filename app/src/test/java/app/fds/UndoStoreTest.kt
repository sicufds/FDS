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
            assertTrue(store.tasks().single().undone)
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
}
