package app.fds.files

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import app.fds.tools.files.FileInspectTool
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPOutputStream

/** 读文件在真的安卓系统上走一遍：压缩包组件、数据库、音频靠系统，电脑上的测试测不到。 */
@RunWith(AndroidJUnit4::class)
class FileReadDeviceTest {
    private val c = ApplicationProvider.getApplicationContext<Context>(); private val dir = File(c.cacheDir, "read-test"); private val tool = FileInspectTool(c)
    @Before fun start() { dir.deleteRecursively(); dir.mkdirs() }
    @After fun stop() { dir.deleteRecursively() }
    private fun look(f: File, vararg a: Pair<String, String>): JsonObject = tool.look(f, JsonObject(a.associate { it.first to JsonPrimitive(it.second) }))
    private val text = "你好，文件".toByteArray()

    @Test fun packsOpenOnAndroid() {
        fun tar(o: OutputStream) = TarArchiveOutputStream(o, "UTF-8").use { t -> t.putArchiveEntry(TarArchiveEntry("a/b.txt").also { it.size = text.size.toLong() }); t.write(text); t.closeArchiveEntry() }
        val all = listOf(File(dir, "a.7z").also { f -> SevenZOutputFile(f).use { z -> z.putArchiveEntry(z.createArchiveEntry(f, "a/b.txt")); z.write(text); z.closeArchiveEntry() } },
            File(dir, "a.tar").also { tar(it.outputStream()) }, File(dir, "a.tgz").also { tar(GZIPOutputStream(it.outputStream())) },
            File(dir, "a.tbz").also { tar(BZip2CompressorOutputStream(it.outputStream())) }, File(dir, "a.txz").also { tar(XZCompressorOutputStream(it.outputStream())) })
        for (f in all) { assertTrue(f.name, "a/b.txt" in look(f)["files"].toString()); assertTrue(f.name, "你好，文件" in look(f, "entry" to "a/b.txt")["text"].toString()) }
    }

    @Test fun databaseIsReadWithoutLeavingAnything() {
        val f = File(dir, "数据"); SQLiteDatabase.openOrCreateDatabase(f, null).use { d -> d.execSQL("CREATE TABLE 人(名字 TEXT, 年龄 INTEGER, 图 BLOB)"); for (i in 1..60) d.execSQL("INSERT INTO 人 VALUES('小$i', $i, x'0102')") }
        File(dir, "数据-journal").delete(); val before = f.readBytes()
        assertTrue("人：60 行；名字 TEXT、年龄 INTEGER" in look(f)["tables"].toString())
        val one = look(f, "entry" to "人"); assertTrue("小50" in one["text"].toString() && "小51" !in one["text"].toString()); assertTrue("（2 字节）" in one["text"].toString()); assertEquals("50", one["next_offset"].toString())
        assertTrue("小60" in look(f, "entry" to "人", "offset" to "50")["text"].toString())
        assertEquals(listOf("数据"), dir.list()!!.toList()); assertTrue(before.contentEquals(f.readBytes())); assertTrue(c.cacheDir.list()!!.none { it.startsWith("look") })
    }

    @Test fun soundGivesItsLengthAndUnknownGivesBytes() {
        val n = 16_000; val b = ByteBuffer.allocate(44 + n).order(ByteOrder.LITTLE_ENDIAN); b.put("RIFF".toByteArray()).putInt(36 + n).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16_000).putShort(2).putShort(16).put("data".toByteArray()).putInt(n)
        val f = File(dir, "声音").also { it.writeBytes(b.array()) }; assertEquals("1.0", look(f)["seconds"].toString())
        val odd = File(dir, "怪").also { it.writeBytes(byteArrayOf(0, 1, 2, 3, 0, 9)) }; assertTrue("无法识别" in look(odd).toString()); assertTrue("00000002  02 03" in look(odd, "bytes" to "2,2")["text"].toString())
    }
}
