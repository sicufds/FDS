package app.fds.audit

import app.fds.Bench
import app.fds.StorageUsage
import app.fds.WorkExam
import app.fds.Workflow
import app.fds.Workflows
import app.fds.account.Backup
import app.fds.core.kernel.fs.FsTx
import app.fds.tools.dev.GitHub
import app.fds.tools.files.DataFiles
import java.io.File
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.9.347：不拿错文件，也不把用户的文件弄丢（体验清单 F01、F02、D02–D05、D07、T05、T06）。 */
class KeepFilesTest {
    private fun <T> inDir(f: (File) -> T): T { val d = java.nio.file.Files.createTempDirectory("keep").toFile(); return try { f(d) } finally { d.deleteRecursively() } }

    @Test fun aNamedFolderIsNeverSwappedForAnother() {
        assertFalse(DataFiles.candidates("files/新稿/report.pdf").any { it == "files/report.pdf" || it == "files/out/report.pdf" })
        assertTrue(DataFiles.candidates("report.pdf").containsAll(listOf("files/report.pdf", "files/out/report.pdf")))
        assertTrue(DataFiles.candidates("out/a.png").contains("files/out/a.png"))
    }

    @Test fun twoSourcesToOnePlaceAreReported() {
        val c = DataFiles.clashes(listOf("files/A/report.pdf" to "Download/report.pdf", "files/B/Report.pdf" to "Download/Report.pdf", "files/x.txt" to "Download/x.txt"))
        assertEquals(1, c.size); assertEquals(listOf("files/A/report.pdf", "files/B/Report.pdf"), c.values.single())
        assertTrue(DataFiles.clashes(listOf("files/a" to "d/a", "files/b" to "d/b")).isEmpty())
    }

    @Test fun sameRepoNameOfTwoOwnersUsesTwoFolders() = inDir { r ->
        fun meta(owner: String, name: String, dir: String?, time: Long) = File(r, ".meta_${owner}_$name.json").run {
            writeText("{\"repo\":\"$owner/$name\"" + (if (dir == null) "" else ",\"dir\":\"$dir\"") + "}"); setLastModified(time) }
        assertEquals("demo", GitHub.folder(r, "A/demo"))
        meta("A", "demo", "demo", 1_000_000)
        assertEquals("demo", GitHub.folder(r, "A/demo")); assertEquals("demo@B", GitHub.folder(r, "B/demo"))
        meta("B", "demo", "demo@B", 2_000_000)
        assertEquals("demo", GitHub.folder(r, "A/demo")); assertEquals("demo@B", GitHub.folder(r, "B/demo"))
        // 旧记录：两个都说在 demo，后拉的那个才是
        meta("A", "old", null, 1_000_000); meta("B", "old", null, 2_000_000)
        assertEquals("old", GitHub.folder(r, "B/old")); assertEquals("old@A", GitHub.folder(r, "A/old"))
        // 名字只是结尾相同的不算
        meta("A", "my_x", "my_x", 1); assertEquals("x", GitHub.folder(r, "B/x"))
    }

    @Test fun folderStampSeesSameLengthEditsAndEmptyFolders() = inDir { r ->
        val d = File(r, "d/sub").apply { mkdirs() }.parentFile; val f = File(d, "sub/a.txt").apply { writeText("A") }
        val before = FsTx.stamp(d); assertEquals(before, FsTx.stamp(d))
        f.writeText("B"); assertNotEquals(before, FsTx.stamp(d))
        f.writeText("A"); assertEquals(before, FsTx.stamp(d))
        File(d, "空").mkdirs(); assertNotEquals(before, FsTx.stamp(d))
    }

    @Test fun recycleTrimsOneOwnItemAtATime() = inDir { r ->
        val own = File(r, "own").apply { mkdirs() }
        val items = (1..3).map { File(own, "${1000 + it}_abcd__f$it.bin").apply { writeBytes(ByteArray(100)) } }
        val phone = File(r, "1500__p.bin").apply { writeBytes(ByteArray(100)) }
        assertEquals(100, StorageUsage.trimToCap(r, 350))
        assertFalse(items[0].exists()); assertTrue(items[1].exists() && items[2].exists() && phone.exists())
        assertEquals(1002L, StorageUsage.recycled(r).first { it.first == items[1] }.second)
    }

    @Test fun backupNamesEveryFileItLeavesOut() = inDir { r ->
        File(r, "userfiles").mkdirs(); File(r, "userfiles/ok.txt").writeText("ok")
        java.io.RandomAccessFile(File(r, "userfiles/exact.bin"), "rw").use { it.setLength(Backup.MAX_ONE) }
        java.io.RandomAccessFile(File(r, "userfiles/big.bin"), "rw").use { it.setLength(Backup.MAX_ONE + 1) }
        val left = ArrayList<String>(); val out = java.io.ByteArrayOutputStream()
        ZipOutputStream(out).use { Backup.addDir(it, r, File(r, "userfiles"), "files/", left) }
        assertEquals(1, left.size); assertTrue(left[0].startsWith("userfiles/big.bin"))
        val names = java.util.zip.ZipInputStream(out.toByteArray().inputStream()).use { z -> generateSequence { z.nextEntry }.map { it.name }.toSet() }
        assertEquals(setOf("files/userfiles/ok.txt", "files/userfiles/exact.bin"), names)
    }

    @Test fun examsUseTheirOwnFoldersAndNames() {
        for (c in WorkExam.CASES) { val g = Bench.goalFor(c, "0101"); assertFalse(c.id, Regex("files/exam(?!-0101)|FDS考试(?!-0101)").containsMatchIn(g)) }
        for (c in Bench.CASES) assertFalse(c.id, Bench.goalFor(c, "0101").let { it.contains("fds-check.txt") || it.contains("fds-list.txt") })
        assertTrue(Bench.goalFor(Bench.CASES.first { it.id == "file" }, "0101").contains("fds-check-0101.txt"))
    }

    @Test fun workflowRenameNeverReplacesAnother() {
        val l = listOf(Workflow("A", listOf("1")), Workflow("B", listOf("2")))
        assertTrue(Workflows.taken(l, "B", "A")); assertTrue(Workflows.taken(l, "B", null))
        assertFalse(Workflows.taken(l, "A", "A")); assertFalse(Workflows.taken(l, "C", "A"))
    }

    @Test fun wrongMinutesAreNotTheFullHour() {
        assertEquals(-1 to 0, Workflows.time(" ")); assertEquals(7 to 30, Workflows.time("07:30")); assertEquals(7 to 5, Workflows.time("7：05"))
        for (x in listOf("07:xy", "07", "24:00", "07:60", "07:3")) assertNull(x, Workflows.time(x))
    }
}
