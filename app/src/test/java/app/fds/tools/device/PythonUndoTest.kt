package app.fds.tools.device

import app.fds.UndoStore
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PythonUndoTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun firstImageSurvivesTwoRunsAndNewTaskGetsItsOwn() {
        val root = tmp.newFolder("ws")
        val store = UndoStore(tmp.newFolder("undo"))
        val a = File(root, "a").apply { writeText("old") }
        val b = File(root, "b")
        File(root, "large").writeBytes(ByteArray(100000))
        var calls = 0
        fun session(id: String, run: String) = PythonUndo(root, {
            calls++
            store.forPython(run).beforeChange(id, "Python", it)
            true
        }, { true }, { store.forPython(run).finishPython(id, it) })
        val first = session("1", "r1")
        assertTrue(first.beforeWrite("a"))
        a.writeText("intermediate")
        assertTrue(first.beforeWrite("a"))
        assertEquals(1, calls)
        first.complete()
        val second = session("1", "r2")
        assertTrue(second.beforeWrite("a"))
        assertTrue(second.beforeWrite("b"))
        assertTrue(a.renameTo(b))
        assertEquals(3L, store.usedBytes())
        assertEquals(2, store.tasks().single().changes.size)
        second.complete()
        val third = session("2", "r3")
        assertTrue(third.beforeWrite("b"))
        third.complete()
        assertEquals(2, store.tasks().size)
        store.undo("1")
        assertEquals("old", a.readText())
        assertFalse(b.exists())
    }

    @Test fun endedTaskCannotReuseCachedApproval() {
        var active = true
        val session = PythonUndo(tmp.root, { true }, { true }, live = { active })
        assertTrue(session.beforeWrite("a"))
        active = false
        assertFalse(session.beforeWrite("a"))
        assertFalse(session.beforeWrite("b"))
    }

    @Test fun failedBackupDoesNotWhitelistRetry() {
        var calls = 0
        val s = PythonUndo(tmp.root, { ++calls > 1 }, { true })
        assertFalse(s.beforeWrite("a"))
        assertTrue(s.beforeWrite("a"))
        assertTrue(s.beforeWrite("a"))
        assertEquals(2, calls)
    }

    @Test fun rejectsAliasesDirectoriesAndEscapesBeforeCallback() {
        val root = tmp.newFolder("ws")
        val dir = File(root, "dir").apply { mkdir() }
        Files.createSymbolicLink(File(root, "link").toPath(), dir.toPath())
        Files.createSymbolicLink(File(root, "broken").toPath(), File(root, "absent").toPath())
        File(root, "hard").writeText("v")
        val s = PythonUndo(root, { fail("unexpected backup"); true }, { false })
        for (p in listOf("", ".", "..", "/outside", "dir/../x", "dir", "link/x", "broken", "hard"))
            assertFalse(p, s.beforeWrite(p))
    }

    @Test fun interruptedRunOrSubsequentEditPreventsWholeRenameUndo() {
        val store = UndoStore(tmp.newFolder("undo"))
        val a = tmp.newFile("a").apply { writeText("original") }
        val b = File(tmp.root, "b")
        store.forPython("r").beforeChange("1", "Python", a)
        store.forPython("r").beforeChange("1", "Python", b)
        assertTrue(a.renameTo(b))
        store.undo("1")
        assertFalse(a.exists())
        assertEquals("original", b.readText())
        store.forPython("r").finishPython("1", setOf(a.path, b.path))
        b.writeText("modified")
        store.undo("1")
        assertFalse(a.exists())
        assertEquals("modified", b.readText())
        assertFalse(store.tasks().single().undone)
    }

    @Test fun corruptObjectAndBrokenIndexNeverAuthorizeAWrite() {
        val root = tmp.newFolder("undo")
        val store = UndoStore(root)
        val a = tmp.newFile("a").apply { writeText("old") }
        store.forPython("r").beforeChange("1", "Python", a)
        a.writeText("new")
        store.forPython("r").finishPython("1", setOf(a.path))
        store.objectFile(store.tasks().single().changes.single().hash!!).writeText("bad")
        store.undo("1")
        assertEquals("new", a.readText())
        assertTrue(runCatching { store.forPython("s").beforeChange("1", "Python", a) }.isFailure)
        val index = File(root, "tasks.json").apply { writeText("[") }
        assertTrue(runCatching { store.forPython("s").beforeChange("2", "Python", a) }.isFailure)
        assertEquals("[", index.readText())
    }
}
