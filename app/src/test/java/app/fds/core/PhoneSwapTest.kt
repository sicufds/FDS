package app.fds.core

import app.fds.UndoStore
import app.fds.core.kernel.fs.*
import app.fds.update.JournalScan
import java.io.File
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

class PhoneSwapTest {
    @get:Rule val tmp = TemporaryFolder()
    private val savedSync = JournalScan.dirSync
    private val root by lazy { tmp.newFolder("phone").canonicalFile }
    private val dir by lazy { tmp.newFolder("fstx") }
    private val store by lazy { UndoStore(tmp.newFolder("undo")) }
    private val f by lazy { File(root,"Docs/a.txt").apply { parentFile!!.mkdir(); writeText("one") } }
    private val id = "phone:task:abc"
    @Before fun init() { JournalScan.dirSync = {} }
    @After fun reset() { JournalScan.dirSync = savedSync }

    private fun plan(text: String, restore: Boolean = false) =
        PhoneSwap(id,"Docs/a.txt", PhoneSwap.hash(PhoneSwap.read(f)), restore, text.toByteArray())
    private fun runTx(tx: PhoneSwap, approved: String = tx.fingerprint, auth: () -> File = { f }) {
        FsTx.replacePhone(tx, approved, root, dir, store, auth)
    }

    @Test fun repeatedWritesKeepOnlyFirstImageAndRestoreNeedsItsOwnTransaction() {
        runTx(plan("two"))
        runTx(plan("three"))
        assertEquals(3L, store.usedBytes())
        assertEquals(1, store.tasks().single().changes.size)
        assertTrue(JournalScan.unresolved(dir).isEmpty())
        assertEquals(0, FsTx.undo(root, dir.listFiles()!!.first()).first)
        store.undo(id)
        assertEquals("three", f.readText())
        runTx(plan("one", true))
        assertEquals("one", f.readText())
        assertTrue(store.tasks().single().undone)
        assertTrue(JournalScan.unresolved(dir).isEmpty())
    }

    @Test fun changedSourceOrWrongApprovalNeverWrites() {
        val first = plan("two")
        assertThrows(IllegalStateException::class.java) { runTx(first, plan("other").fingerprint) }
        f.writeText("manual")
        assertThrows(IllegalStateException::class.java) { runTx(first) }
        assertEquals("manual", f.readText())
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test fun stoppedBeforeRenameLeavesNoBlockOrBackupReference() {
        var calls = 0
        assertThrows(IllegalStateException::class.java) { runTx(plan("new")) { check(++calls < 3); f } }
        assertEquals("one", f.readText())
        assertEquals(1, f.parentFile!!.listFiles()!!.size)
        assertTrue(JournalScan.unresolved(dir).isEmpty())
        assertTrue(store.tasks().isEmpty())
        runTx(plan("again"))
        assertEquals("again", f.readText())
    }

    @Test fun interruptedAfterRenameCannotSilentlyReplayOrUndo() {
        val tx = plan("new")
        JournalScan.dirSync = { if (it == f.parentFile) error("sync") }
        assertThrows(IllegalStateException::class.java) { runTx(tx) }
        assertEquals("new", f.readText())
        assertEquals("phone:pending", store.tasks().single().changes.single().post)
        assertEquals("pending", JournalScan.unresolved(dir).single().state)
        store.enforce(0)
        assertEquals(3L, store.usedBytes())
        assertThrows(IllegalStateException::class.java) { runTx(plan("again")) }
        store.undo(id)
        assertEquals("new", f.readText())
    }

    @Test fun changedFileCannotBeUndoneEvenWhenNewPreviewUsesLatestHash() {
        runTx(plan("two"))
        f.writeText("manual")
        assertThrows(IllegalStateException::class.java) { runTx(plan("one", true)) }
        assertEquals("manual", f.readText())
    }

    @Test fun corruptBackupNeverRestores() {
        runTx(plan("two"))
        store.objectFile(store.tasks().single().changes.single().hash!!).writeText("bad")
        assertThrows(IllegalStateException::class.java) { runTx(plan("one", true)) }
        assertEquals("two", f.readText())
    }

    @Test fun oversizedAndBinaryDataRejectedAndWorkerCannotProposeReplacement() {
        assertFalse("replace_text" in FsTx.OPS || "restore_text" in FsTx.OPS)
        assertThrows(IllegalArgumentException::class.java) { plan("a".repeat(PhoneSwap.LIMIT+1)) }
        assertThrows(IllegalArgumentException::class.java) { plan("a\u0000b") }
    }

    @Test fun journalBindsOriginalResultAndBackupIdWithoutStoringText() {
        val tx = plan("private payload")
        runTx(tx)
        val journal = dir.listFiles()!!.single()
        val raw = journal.readText()
        assertFalse(raw.contains("private payload"))
        assertTrue(JournalScan.items(journal.readLines())!!.isEmpty())
        for (field in listOf(tx.id, tx.before, tx.after, tx.path)) {
            assertNull(JournalScan.items(raw.replace(field, "different").lines()))
        }
        store.enforce(0, setOf("task"))
        assertEquals(3L, store.usedBytes())
    }

    @Test fun modelEditRequiresUniqueSourceIncludingOverlappingMatches() {
        assertEquals("aXYZc", PhoneDirect.editText("abc","b","XYZ"))
        assertEquals("ac", PhoneDirect.editText("abc","b",""))
        for (find in listOf("", "aa", "z")) {
            assertThrows(IllegalArgumentException::class.java) { PhoneDirect.editText("aaa", find, "x") }
        }
        // 报错要说清是找不到，还是出现了几次、在哪几行
        val text = "例会\n周三下午\n下次：周三"
        fun why(find: String) = assertThrows(PhoneDirect.NoMatch::class.java) { PhoneDirect.editText(text, find, "x") }.message!!
        assertTrue(why("周三"), "出现了 2 次（第 2、3 行）" in why("周三")); assertTrue(why("周五"), "没有「周五」" in why("周五"))
        assertEquals("例会\n周四下午\n下次：周四", PhoneDirect.editText(text, "周三", "周四", true))
        assertThrows(PhoneDirect.NoMatch::class.java) { PhoneDirect.editText(text, "周五", "x", true) }
    }

    @Test fun concurrentCreatorIsNeverTruncatedOrRegistered() {
        var captured = false
        assertThrows(java.nio.file.FileAlreadyExistsException::class.java) {
            app.fds.UndoLog.createExclusive(f, byteArrayOf(1)) { captured = true }
        }
        assertFalse(captured)
        assertEquals("one", f.readText())
        val fresh = File(root, "new.txt")
        app.fds.UndoLog.createExclusive(fresh, "hello".toByteArray()) { captured = true }
        assertTrue(captured)
        assertEquals("hello", fresh.readText())
    }
}
