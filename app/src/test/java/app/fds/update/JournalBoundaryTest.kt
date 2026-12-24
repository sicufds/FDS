package app.fds.update

import app.fds.core.kernel.fs.FsTx
import app.fds.core.kernel.grant.*
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class JournalBoundaryTest {
    @get:Rule val folder = TemporaryFolder()
    private val begin = """{"state":"begin","fingerprint":"${"a".repeat(64)}"}"""
    private fun row(state: String) = """{"i":0,"op":"move","path":"A/x","to":"B/x","state":"$state","extra":"","post":""}"""
    private fun journal(state: String = "unknown") = folder.newFile("1.jsonl").apply {
        writeText(listOf(begin, row("pending"), row(state)).joinToString("\n") + "\n")
    }
    private fun item() = JournalScan.unresolved(folder.root).single()

    @Test fun staleSnapshot() {
        val f = journal()
        val old = item()
        f.writeText(f.readText().replace("a".repeat(64), "b".repeat(64)))
        val before = f.readText()
        runCatching { JournalScan.resolveByUser(old) }
        assertEquals(before, f.readText())
        assertTrue(JournalScan.anyUnknown(folder.root))
    }
    @Test fun duplicateClick() {
        val f = journal("failed")
        val old = item()
        JournalScan.resolveByUser(old)
        val once = f.readText()
        assertFalse(JournalScan.anyUnknown(folder.root))
        runCatching { JournalScan.resolveByUser(old) }
        assertEquals(once, f.readText())
    }
    @Test fun corruptIsNotAnOperation() {
        val f = journal()
        f.appendText("{broken")
        runCatching { JournalScan.resolveByUser(item()) }
        assertTrue(JournalScan.anyUnknown(folder.root))
        assertTrue(f.readText().endsWith("{broken"))
    }
    @Test fun oldBlanketMarkerCannotClearDamage() {
        journal().appendText("{broken\n{\"state\":\"resolved_file\"}\n")
        assertTrue(JournalScan.anyUnknown(folder.root))
    }
    @Test fun invalidDirectoryBlocks() {
        assertTrue(JournalScan.anyUnknown(folder.newFile("notDir")))
    }
    @Test fun noopCannotClearUnknown() {
        journal().appendText(row("noop"))
        assertTrue(JournalScan.anyUnknown(folder.root))
    }
    @Test fun mismatchedOperation() {
        assertTrue(JournalScan.unknown(listOf(begin, row("pending"), row("done").replace("A/x","C/x"))))
    }
    @Test fun conflictingCase() {
        journal()
        assertTrue(JournalScan.conflicts(item(), listOf("b/y")))
    }
    @Test fun oldConfirmationCannotMoveReplacement() {
        val f = journal()
        JournalScan.resolveByUser(item())
        val dest = File(folder.newFolder("B"), "x").apply { writeText("new") }
        FsTx.undo(folder.root, f)
        assertTrue(dest.exists())
        assertFalse(File(folder.root, "A/x").exists())
    }
    @Test fun partialBatchRetainsUnknownOutcome() {
        val m = FsTx.Manifest(listOf(FsTx.Op("mkdir","first"), FsTx.Op("mkdir","second")))
        val permit = CommitPermit("g","l",m.fingerprint,1,Scope(FsTx.writeKeys(m)))
        var result: Outcome? = null
        val gate = object : FsTx.Gate {
            override fun start() = true
            override fun check(resourceKey: String) = true
            override fun close(outcome: Outcome) { result = outcome }
        }
        FsTx.apply(m, permit, gate, folder.root, File(folder.root,"x.jsonl"), { error("unused") },
            isCancelled = { File(folder.root, "first").exists() })
        assertTrue(File(folder.root,"first").isDirectory)
        assertFalse(File(folder.root,"second").exists())
        assertEquals(Outcome.UNKNOWN, result)
    }
    @Test fun failedMkdirAfterCreatingParent() {
        val m = FsTx.Manifest(listOf(FsTx.Op("mkdir","parent/" + "x".repeat(300))))
        val p = CommitPermit("g","l",m.fingerprint,1,Scope(FsTx.writeKeys(m)))
        var outcomeSeen: Outcome? = null
        val gate = object : FsTx.Gate {
            override fun start() = true
            override fun check(resourceKey: String) = true
            override fun close(outcome: Outcome) { outcomeSeen = outcome }
        }
        val result = FsTx.apply(m,p,gate,folder.root,File(folder.root,"x.jsonl"),{ error("unused") })
        assertFalse(result.ok)
        assertTrue(File(folder.root,"parent").isDirectory)
        assertEquals(Outcome.UNKNOWN, outcomeSeen)
        assertEquals("unknown",item().state)
    }
    @Test fun admissionRejectsOverlap() {
        val a = Admission { }
        assertTrue(a.tryEnter())
        assertTrue(runCatching { a.review { } }.isFailure)
        a.exit()
        a.review {
            assertFalse(a.tryEnter())
            assertFalse(a.awaitIdle(0))
            assertTrue(runCatching { a.review { } }.isFailure)
        }
        assertTrue(a.awaitIdle(0))
        a.close()
        assertTrue(runCatching { a.review { } }.isFailure)
    }
    @Test fun twoReviewersOnlyOneAppend() {
        val f = journal()
        val snapshot = item()
        val barrier = java.util.concurrent.CyclicBarrier(2)
        val success = java.util.concurrent.atomic.AtomicInteger()
        val threads = List(2) { kotlin.concurrent.thread {
            barrier.await(5, java.util.concurrent.TimeUnit.SECONDS)
            if (runCatching { JournalScan.resolveByUser(snapshot) }.isSuccess) success.incrementAndGet()
        } }
        threads.forEach { it.join(5000); assertFalse(it.isAlive) }
        assertEquals(1,success.get())
        assertEquals(1,f.readLines().count { it.contains("resolved") })
        assertFalse(JournalScan.anyUnknown(folder.root))
        f.writeText(f.readText().replace("A/x","C/x"))
        assertTrue(JournalScan.anyUnknown(folder.root))
    }
}
