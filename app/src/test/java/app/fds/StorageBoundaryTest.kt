package app.fds

import app.fds.core.execution.AuditEvent
import app.fds.core.kernel.FileAuditSink
import app.fds.core.kernel.fs.FsTx
import app.fds.update.*
import java.io.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StorageBoundaryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun overwriteHasExactlyOneRecoverySource() {
        for (tool in listOf("fs.write", "fs.edit", "ws.export")) {
            assertTrue(tool in PhoneOverwrite.tools)
            for (skip in listOf(false, true)) {
                val dir = folder.newFolder()
                val target = File(dir, "text").apply { writeText("old") }
                val undo = File(dir, "undo")
                val bin = File(dir, "bin")
                PhoneOverwrite.run(target, skip, { target.copyTo(undo) }, { target.copyTo(bin) }) {
                    target.writeText("new")
                }
                assertEquals(skip, bin.exists())
                assertEquals(!skip, undo.exists())
                (if (skip) bin else undo).copyTo(target, true)
                assertEquals("old", target.readText())
            }
        }
        assertFalse("fs.delete" in PhoneOverwrite.tools)
    }

    @Test fun noWriteAfterBackupFailureAndNewFileStillRecorded() {
        val file = folder.newFile()
        file.writeText("old")
        for (skip in listOf(false, true)) {
            assertTrue(runCatching {
                PhoneOverwrite.run(file, skip, { error("full") }, { error("full") }) { file.writeText("lost") }
            }.isFailure)
            assertEquals("old", file.readText())
        }
        file.delete()
        var recorded = false
        PhoneOverwrite.run(file, true, { recorded = true }, { fail() }) { assertTrue(recorded); file.writeText("ok") }
    }

    @Test fun retentionNeverSplitsGroupOrEvictsPinnedBackup() {
        val rows = listOf(1 to 1, 2 to 1, 3 to 3)
        val sizes = mapOf(1 to 7L, 2 to 4L, 3 to 5L)
        assertEquals(setOf(1,2), UndoRetention.drop(rows, sizes, emptySet(), 2, 15))
        assertEquals(setOf(2), UndoRetention.drop(rows.drop(1), sizes.filterKeys { it > 1 }, emptySet(), 60, 8))
        assertTrue(runCatching { UndoRetention.drop(rows, sizes, setOf(1), 60, 15) }.isFailure)
        assertTrue(runCatching { UndoRetention.drop(rows, sizes, emptySet(), 60, 4) }.isFailure)
    }

    @Test fun recycleRefusesExcessWithoutEvictingAndAvoidsNameCollision() {
        val dir = folder.newFolder()
        val f = folder.newFile().apply { writeText("abcd") }
        val a = RecycleBudget.destination(dir, f, "dir/a", 4, 100)
        f.copyTo(a)
        assertTrue(runCatching { RecycleBudget.destination(dir, f, "dir/a", 7, 100) }.isFailure)
        assertEquals("abcd", a.readText())
        assertEquals("abcd", f.readText())
        assertNotEquals(a, RecycleBudget.destination(dir, f, "dir/a", 8, 100))
    }

    @Test fun auditRotatesBeforeUtf8OverflowAndRejectsFailedRename() {
        val d = folder.newFolder()
        val f = File(d, "audit.log")
        val old = File(d, "audit.log.1")
        val sink = FileAuditSink { d }
        val event = AuditEvent(1, "id\r\n", "工具", "好")
        RandomAccessFile(f,"rw").use { it.setLength(FileAuditSink.MAX - 1) }
        old.mkdirs()
        File(old, "retain").writeText("x")
        sink.record(event)
        assertFalse(sink.healthy)
        assertEquals(FileAuditSink.MAX - 1, f.length())
        old.deleteRecursively()
        sink.record(event)
        assertTrue(sink.healthy)
        assertEquals(FileAuditSink.MAX - 1, old.length())
        assertEquals(1, f.readLines().size)
        assertEquals(FileAuditSink.line(event), f.readText())
    }

    @Test fun diagnosticLogsRetainWholeUtf8LinesAndSevenFiles() {
        val d = folder.newFolder()
        val f = File(d, "activity")
        repeat(40) { BoundedLogs.append(f, "测试$it\n", 50) }
        assertTrue(f.length() <= 50)
        assertFalse(f.readText().contains('\uFFFD'))
        assertTrue(f.readText().endsWith("测试39\n"))
        for (day in 10..20) BoundedLogs.terminal(File(d,"2026-01-$day.log"), "record\n")
        assertEquals(7, d.listFiles()!!.count { it.extension == "log" })
        assertTrue(f.exists())
    }

    @Test fun exportCacheIgnoresUnrelatedFilesAndBoundsCopies() {
        val dir = folder.newFolder()
        val other = File(dir,"keep.bin").apply { writeText("keep") }
        repeat(24) { BoundedLogs.export(File(dir,"log$it.txt"), "test") }
        assertEquals(16,dir.listFiles()!!.count { it.extension=="txt" })
        assertEquals("keep",other.readText())
        val newest = File(dir,"log23.txt")
        assertTrue(runCatching { BoundedLogs.export(newest, "x".repeat(BoundedLogs.DAY+1)) }.isFailure)
        assertEquals("test", newest.readText())
    }

    @Test fun journalAdmissionPreservesEvidence() {
        val d = folder.newFolder()
        val f = File(d,"next.jsonl")
        assertTrue(FsTx.journalRoom(f))
        val bad = File(d, "unknown.jsonl")
        RandomAccessFile(bad,"rw").use { it.setLength(240L*1024*1024+1) }
        assertFalse(FsTx.journalRoom(f))
        assertTrue(bad.exists())
        assertFalse(f.exists())
    }

    @Test fun boundedResumeRejectsBeforeOverflow() {
        val out = ByteArrayOutputStream()
        UpdateStorage.copy(byteArrayOf(1).inputStream(), out, UpdateStorage.MAX-1)
        assertTrue(runCatching { UpdateStorage.copy(byteArrayOf(2).inputStream(),out,UpdateStorage.MAX) }
            .exceptionOrNull() is UpdateStorage.Full)
        assertEquals(1, out.size())
        assertTrue(runCatching { UpdateStorage.checkSize(1,Long.MAX_VALUE) }.isFailure)
        assertTrue(runCatching { UpdateStorage.validateVersion("../bad") }.isFailure)
    }

    @Test fun resumeChecksStartLengthAndFinalLimit() {
        assertEquals(100L,UpdateStorage.rangeTotal(90,10,"bytes 90-99/100"))
        for (h in listOf(null,"bytes 0-9/100","bytes 90-94/100","bytes 90-99/99","bytes 90-99/536870913")) {
            assertTrue(runCatching { UpdateStorage.rangeTotal(90,10,h) }.isFailure)
        }
    }

    @Test fun pruneOnlyObsoleteDownloadCache() {
        val dir = folder.newFolder()
        val keep = listOf("FDS-1.2.apk", "FDS-1.2.apk.part", "other.apk", "state.properties")
        (keep + "FDS-1.1.apk.part" + "FDS-1.1.apk").forEach { File(dir,it).writeText("ok") }
        UpdateStorage.prune(File(dir,keep.first()))
        assertEquals(keep.toSet(),dir.list()!!.toSet())
    }

    @Test fun lateDiscardCannotInvalidateNewPlan() {
        val tickets = Tickets<Any>()
        val a = Any()
        val b = Any()
        tickets.replace(a)
        tickets.replace(b)
        assertFalse(tickets.discard(a))
        tickets.consume(b)
        tickets.replace(a)
        assertTrue(tickets.discard(a))
        assertTrue(runCatching { tickets.consume(a) }.isFailure)
    }

    private val none = object : InstallerPort {
        override fun ownSessions() = emptySet<Int>()
        override fun createParent(): Int = error("unexpected")
        override fun createChild(pkg: String): Int = error("unexpected")
        override fun open(id: Int): InstallSession = error("unexpected")
        override fun abandon(id: Int) = error("unexpected")
    }

    @Test fun retryReusesArchiveAndFullStorePreservesOriginal() {
        val d = folder.newFolder()
        val f = File(d,"state.properties").apply { writeText("bad") }
        val a = UpdateRecord.archiveCorrupt(f, f.readBytes(), none)
        assertEquals(a, UpdateRecord.archiveCorrupt(f, f.readBytes(), none))
        repeat(31) { File(d,"state.corrupt.$it.bak").writeText("other") }
        assertEquals(a, UpdateRecord.archiveCorrupt(f, f.readBytes(), none))
        f.writeText("changed")
        assertTrue(runCatching { UpdateRecord.archiveCorrupt(f, f.readBytes(), none) }.isFailure)
        assertEquals("changed", f.readText())
        assertEquals("bad", a.readText())
    }
}
