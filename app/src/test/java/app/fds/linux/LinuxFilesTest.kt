package app.fds.linux

import app.fds.core.cage.Cls
import app.fds.core.tool.ToolBook
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.junit.Assert.*
import org.junit.Test

/** 环境里的内容不可信：打包送出来的东西，一样都不能落到目标文件夹外面。 */
class LinuxFilesTest {
    private val base = Files.createTempDirectory("linux").toFile()
    private fun dir(n: String) = File(base, n).apply { mkdirs() }
    private fun tar(f: TarArchiveOutputStream.() -> Unit) = ByteArrayOutputStream().also { o -> TarArchiveOutputStream(o, "UTF-8").use { it.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX); it.f() } }.toByteArray()
    private fun TarArchiveOutputStream.file(n: String, t: String, m: Int = 420) { val b = t.toByteArray(); putArchiveEntry(TarArchiveEntry(n, true).apply { size = b.size.toLong(); mode = m }); write(b); closeArchiveEntry() }
    private fun TarArchiveOutputStream.link(n: String, to: String, hard: Boolean = false) { putArchiveEntry(TarArchiveEntry(n, if (hard) TarConstants.LF_LINK else TarConstants.LF_SYMLINK, true).apply { linkName = to }); closeArchiveEntry() }
    private fun TarArchiveOutputStream.folder(n: String, m: Int = 493) { putArchiveEntry(TarArchiveEntry("$n/", true).apply { mode = m }); closeArchiveEntry() }
    private fun gz(b: ByteArray) = ByteArrayInputStream(ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(b) } }.toByteArray())
    private fun fails(f: () -> Unit) = try { f(); false } catch (_: IOException) { true }

    @Test fun onlyPlainFilesComeOut() {
        val to = dir("a"); val outside = File(base, "outside").apply { writeText("原样") }
        val got = LinuxFiles.take(ByteArrayInputStream(tar { folder("p"); file("p/好.txt", "内容"); link("p/l", outside.path); link("p/h", "p/好.txt", hard = true); file("../outside", "坏"); file(outside.path, "坏"); file("p/l2/../../../outside", "坏")
            putArchiveEntry(TarArchiveEntry("p/fifo", TarConstants.LF_FIFO)); closeArchiveEntry() }), to, 1000)
        assertEquals("原样", outside.readText()); assertEquals(listOf("p", "p/好.txt"), to.walkTopDown().drop(1).map { it.relativeTo(to).path }.toList()); assertEquals(6, got.skipped); assertEquals("内容", File(to, "p/好.txt").readText())
    }

    @Test fun aLinkCannotBecomeTheParentOfALaterFile() {
        val to = dir("b"); val out = dir("b-out"); LinuxFiles.take(ByteArrayInputStream(tar { link("x", out.path); file("x/evil", "坏") }), to, 1000)
        assertEquals(0, out.list()!!.size); assertTrue(File(to, "x/evil").isFile)
    }

    @Test fun limitsHold() {
        assertTrue(fails { LinuxFiles.take(ByteArrayInputStream(tar { file("big", "x".repeat(5000)) }), dir("c"), 1000) })
        assertTrue(fails { LinuxFiles.take(ByteArrayInputStream(tar { for (i in 0..5) file("f$i", "") }), dir("d"), 1000, most = 5) })
        assertTrue("不往已有内容的文件夹里放", fails { dir("e"); File(base, "e/x").writeText(""); LinuxFiles.take(ByteArrayInputStream(tar { }), dir("e"), 10) })
    }

    @Test fun theImageKeepsLinksModesAndHardLinks() {
        val to = dir("i"); LinuxFiles.unpackImage(gz(tar { folder("usr"); folder("usr/bin"); link("bin", "usr/bin"); file("usr/bin/perl", "P", 493); link("usr/bin/perl5", "usr/bin/perl", hard = true); link("etc-link", "/etc/passwd"); file("bin/through", "T"); folder("ro", 365); file("ro/f", "R", 292) }), to)
        assertTrue(Files.isSymbolicLink(File(to, "bin").toPath())); assertEquals("P", File(to, "usr/bin/perl5").readText()); assertTrue(File(to, "usr/bin/perl").canExecute() && File(to, "usr/bin/perl5").canExecute()); assertEquals("T", File(to, "usr/bin/through").readText()); assertEquals("R", File(to, "ro/f").readText())
        val out = dir("i-out"); for (bad in listOf<TarArchiveOutputStream.() -> Unit>({ link("x", out.path); file("x/evil", "坏") }, { file("../evil", "坏") }, { link("x", ".."); file("x/evil", "坏") })) assertTrue(fails { LinuxFiles.unpackImage(gz(tar(bad)), File(base, "bad" + System.nanoTime()).apply { mkdirs() }) })
        assertEquals(0, out.list()!!.size); assertFalse(File(base, "evil").exists())
        val keep = File(out, "keep").apply { writeText("在") }; Files.createSymbolicLink(File(to, "away").toPath(), out.toPath()); LinuxFiles.wipe(to); assertFalse(to.exists()); assertEquals("在", keep.readText())
    }

    @Test fun aFolderSurvivesTheRoundTrip() {
        val f = dir("s"); File(f, "一/二").mkdirs(); File(f, "一/二/长".padEnd(150, 'x') + ".txt").writeText("你好"); File(f, "空").writeText(""); Files.createSymbolicLink(File(f, "l").toPath(), base.toPath())
        val o = ByteArrayOutputStream(); assertEquals(2 to 6L, LinuxFiles.send(f, "名字", o)); val to = dir("s2"); val got = LinuxFiles.take(ByteArrayInputStream(o.toByteArray()), to, 1000); assertEquals(0, got.skipped)
        assertEquals("你好", File(to, "名字/一/二/长".let { "名字/" + File(f, "一/二").list()!!.single().let { n -> "一/二/$n" } }).readText()); assertTrue(File(to, "名字/空").isFile)
        val one = ByteArrayOutputStream(); LinuxFiles.send(File(f, "空"), "改名", one); val to2 = dir("s3"); LinuxFiles.take(ByteArrayInputStream(one.toByteArray()), to2, 10); assertEquals(listOf("改名"), to2.list()!!.toList())
    }

    @Test fun outputIsReadable() {
        assertEquals("红色\n100%\nok", LinuxFiles.readable("\u001b[31m红色\u001b[0m\r\n 10%\r 50%\r100%\nok\u0007")); assertEquals("短", clip("短")); assertTrue(clip("x".repeat(50_000)).length < 12_200)
        assertEquals("ls -l\necho 2", LinuxBox.typed(LinuxBox.session("ls -l\necho 2"))); assertEquals("apt", LinuxBox.typed("apt"))
    }

    @Test fun sendingFilesInCountsAsLeavingThePhone() {
        val e = ToolBook["linux.copy"]!!; assertTrue(Cls.E2 in e.effect.classes); assertFalse(Cls.E2 in e.rule!!(e.effect) { if (it == "to") "workspace" else "" }.classes); assertTrue(Cls.E2 in e.rule!!(e.effect) { if (it == "to") "linux" else "" }.classes); assertTrue(Cls.E2 in e.rule!!(e.effect) { "" }.classes)
        for (t in listOf("linux.run", "linux.job")) ToolBook[t]!!.effect.let { assertEquals(setOf(Cls.D1, Cls.E1), it.classes); assertFalse(it.touchesFds) }
    }
}
