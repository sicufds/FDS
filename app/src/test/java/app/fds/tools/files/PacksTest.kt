package app.fds.tools.files

import app.fds.tools.game.Unsupported
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PacksTest {
    private val files = linkedMapOf("说明.txt" to "你好 fds".toByteArray(), "a/b/图.bin" to ByteArray(70_000) { (it * 31).toByte() }, "空" to ByteArray(0))
    private fun tmp(name: String) = File(Files.createTempDirectory("packs").toFile(), name)
    private fun tar(o: OutputStream) = TarArchiveOutputStream(o, "UTF-8").use { t -> t.setAddPaxHeadersForNonAsciiNames(true); for ((n, b) in files) { t.putArchiveEntry(TarArchiveEntry("./$n").also { it.size = b.size.toLong() }); t.write(b); t.closeArchiveEntry() } }
    private fun all(): Map<String, File> = mapOf(
        "zip" to tmp("a.dat").also { f -> ZipOutputStream(f.outputStream()).use { z -> for ((n, b) in files) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } } },
        "7z" to tmp("a.7z").also { f -> SevenZOutputFile(f).use { z -> for ((n, b) in files) { z.putArchiveEntry(z.createArchiveEntry(f, n).also { it.size = b.size.toLong() }); z.write(b); z.closeArchiveEntry() } } },
        "tar" to tmp("a.tar").also { tar(it.outputStream()) }, "gz" to tmp("a.tgz").also { tar(GZIPOutputStream(it.outputStream())) },
        "bz2" to tmp("a.tbz").also { tar(BZip2CompressorOutputStream(it.outputStream())) }, "xz" to tmp("a.txz").also { tar(XZCompressorOutputStream(it.outputStream())) })
    private fun head(f: File) = Src(f).use { it.part(0, 512) }

    @Test fun everyKindListsReadsAndSaves() { for ((k, f) in all()) {
        assertEquals(k, k, Packs.kind(head(f))); assertEquals(k, files.map { it.key to it.value.size.toLong() }, Packs.list(f, k).map { it.name to it.size })
        for ((n, b) in files) assertArrayEquals("$k $n", b, Packs.read(f, k, n, 1 shl 20)!!.second)
        assertEquals(100, Packs.read(f, k, "a/b/图.bin", 100)!!.second.size); assertNull(Packs.read(f, k, "没有", 10))
        val out = tmp("out"); assertEquals(1, Packs.save(f, k, { it.name.endsWith(".bin") }, { File(out, it.name) }, 1 shl 20))
        assertArrayEquals(k, files["a/b/图.bin"], File(out, "a/b/图.bin").readBytes()); assertEquals("不留半截文件", 1, File(out, "a/b").list()!!.size)
        assertThrows(k, Unsupported::class.java) { Packs.save(f, k, { true }, { File(out, "x/" + it.name) }, 1000) }
    } }

    @Test fun oneSqueezedFileIsNotAnArchive() { val f = tmp("日志.txt.gz"); GZIPOutputStream(f.outputStream()).use { it.write("第一行".toByteArray()) }
        assertEquals("日志.txt", Packs.list(f, "gz").single().name); assertEquals("第一行", String(Packs.read(f, "gz", "日志.txt", 100)!!.second)) }

    @Test fun whatCannotBeReadSaysSo() { val rar = tmp("a.rar").also { it.writeBytes(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 7, 1, 0) + ByteArray(40)) }
        assertEquals("rar", Packs.kind(head(rar))); assertTrue("RAR" in assertThrows(Unsupported::class.java) { Packs.list(rar, "rar") }.message!!)
        val good = all().getValue("xz").readBytes(); val cut = tmp("cut.xz").also { it.writeBytes(good.copyOf(good.size / 2)) }; assertThrows(Exception::class.java) { Packs.list(cut, "xz") } }

    @Test fun bytesAndNames() {
        assertEquals("00000010  41 00" + " ".repeat(43) + " A.", Packs.hex(byteArrayOf(65, 0), 16)); assertEquals(2, Packs.hex(ByteArray(17), 0).lines().size)
        assertEquals("SQLite 数据库", Packs.name("SQLite format 3".toByteArray() + 0)); assertEquals("", Packs.name("普通文字".toByteArray())); assertEquals("", Packs.name(ByteArray(0))); assertEquals("EXPK 资源包（整包加密）", Packs.name("EXPK1234".toByteArray()))
        val f = tmp("s").also { it.writeBytes(ByteArray(10) { i -> i.toByte() }) }
        Src(f, 2, 5).use { s -> assertArrayEquals(byteArrayOf(2, 3), s.part(0, 2)); assertArrayEquals(byteArrayOf(6), s.part(4, 9)); assertEquals(0, s.part(5, 1).size); s.seek(4); assertThrows(java.io.EOFException::class.java) { s.readFully(ByteArray(2)) } }
    }
}
