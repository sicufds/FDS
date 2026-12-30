package app.fds.tools.files

import app.fds.tools.game.Broken
import app.fds.tools.game.Tex
import app.fds.tools.game.TextureCodec
import app.fds.tools.game.Unsupported
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile

/** 文件里的一段：单独的文件是从头到尾，安装包里没压缩的资源是中间一截。只读。 */
internal class Src(val file: File, private val base: Long = 0, size: Long = -1) : Closeable {
    private val f = RandomAccessFile(file, "r")
    private val size = if (size >= 0) size else f.length()
    init { if (base < 0 || base + this.size > f.length()) { f.close(); throw Broken("这一段超出了文件") }; f.seek(base) }
    fun length() = size
    fun seek(at: Long) = f.seek(base + at)
    fun readFully(b: ByteArray, from: Int = 0, n: Int = b.size) { if (f.filePointer - base + n > size) throw java.io.EOFException(); f.readFully(b, from, n) }
    override fun close() = f.close()
    /** 从 at 起最多 n 字节，到头就少给。 */
    fun part(at: Long, n: Int): ByteArray = if (at >= size) ByteArray(0) else ByteArray(minOf(n.toLong(), size - at).toInt()).also { seek(at); readFully(it) }
}

/** 找出 zip（安装包）里一个没压缩的文件从哪开始、多长，这样几个 GB 的资源包不用先解出来。 */
internal object ZipSlice {
    class At(val offset: Long, val size: Long, val stored: Boolean)
    fun find(file: File, name: String): At? = Src(file).use { s ->
        val total = s.length(); val tail = minOf(total, 65_557L).toInt(); val end = s.part(total - tail, tail)
        val e = (end.size - 22 downTo 0).firstOrNull { le(end).getInt(it) == 0x06054b50 } ?: throw Broken("未找到压缩包目录，文件可能未下载完整")
        val b = le(end); val n = b.getShort(e + 10).toInt() and 0xFFFF; val size = u(b.getInt(e + 12)); val at = u(b.getInt(e + 16))
        if (at == 0xFFFFFFFFL || n == 0xFFFF || size > 256L * 1048576 || at + size > total) throw Unsupported("压缩包过大（ZIP64），直接无法读取里面的资源包")
        val d = le(s.part(at, size.toInt())); var p = 0; val want = name.toByteArray()
        while (p + 46 <= d.limit() && d.getInt(p) == 0x02014b50) {
            val len = d.getShort(p + 28).toInt() and 0xFFFF; val more = (d.getShort(p + 30).toInt() and 0xFFFF) + (d.getShort(p + 32).toInt() and 0xFFFF)
            if (len == want.size && p + 46 + len <= d.limit() && want.indices.all { d.get(p + 46 + it) == want[it] }) {
                val local = u(d.getInt(p + 42)); val h = le(s.part(local, 30)); if (h.limit() < 30 || h.getInt(0) != 0x04034b50) throw Broken("压缩包里这个文件的位置不对")
                return At(local + 30 + (h.getShort(26).toInt() and 0xFFFF) + (h.getShort(28).toInt() and 0xFFFF), u(d.getInt(p + 24)), d.getShort(p + 10).toInt() == 0)
            }
            p += 46 + len + more
        }
        null
    }
    private fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
    private fun u(i: Int) = i.toLong() and 0xFFFFFFFFL
}

/** 普通压缩包：zip、7z、tar，和外面再包一层的 gz、bz2、xz。只看、只取，不改。按内容认，不看扩展名。 */
internal object Packs {
    class Item(val name: String, val size: Long)
    private const val MAX = 200_000
    private fun starts(b: ByteArray, vararg v: Int) = b.size >= v.size && v.indices.all { b[it] == v[it].toByte() }
    fun tar(b: ByteArray) = b.size >= 262 && String(b, 257, 5, Charsets.ISO_8859_1) == "ustar"

    /** 空 = 不是压缩包。 */
    fun kind(head: ByteArray): String? = when {
        starts(head, 0x50, 0x4B, 3, 4) || starts(head, 0x50, 0x4B, 5, 6) -> "zip"; starts(head, 0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> "7z"
        starts(head, 0x1F, 0x8B) -> "gz"; starts(head, 0x42, 0x5A, 0x68) && head.size > 9 && starts(head.copyOfRange(4, 10), 0x31, 0x41, 0x59, 0x26, 0x53, 0x59) -> "bz2"; starts(head, 0xFD, 0x37, 0x7A, 0x58, 0x5A, 0) -> "xz"
        starts(head, 0x28, 0xB5, 0x2F, 0xFD) -> "zst"; starts(head, 0x52, 0x61, 0x72, 0x21, 0x1A, 7) -> "rar"; tar(head) -> "tar"; else -> null }

    private fun plain(f: File, kind: String): InputStream { val i = BufferedInputStream(f.inputStream(), 1 shl 16)
        return try { when (kind) { "gz" -> GZIPInputStream(i, 1 shl 16); "bz2" -> BZip2CompressorInputStream(i, true); "xz" -> XZCompressorInputStream(i, true, 65_536)
            "zst" -> { if (f.length() > 64L * 1048576) throw Unsupported("zst 文件超过 64 MB，无法读取"); TextureCodec.unzstd(f.readBytes(), 256 * 1048576).inputStream() }
            "tar" -> i; else -> throw Unsupported("无法读取 $kind") } } catch (e: Throwable) { i.close(); throw e } }

    /** 逐个走一遍。see 返回 false 就停。流只在这一次里能读。 */
    private fun walk(f: File, kind: String, see: (Item, () -> InputStream) -> Boolean) {
        var n = 0; fun on() { if (Thread.currentThread().isInterrupted) throw InterruptedException("已停止"); if (++n > MAX) throw Unsupported("里面的文件超过 $MAX 个") }
        when (kind) {
            "zip" -> ZipFile(f).use { z -> for (e in z.entries()) { on(); if (!e.isDirectory && !see(Item(e.name, e.size)) { z.getInputStream(e) }) return } }
            "7z" -> try { SevenZFile.builder().setFile(f).setMaxMemoryLimitKb(256 * 1024).get().use { z -> for (e in z.entries) { on(); if (!e.isDirectory && !see(Item(e.name.orEmpty(), e.size)) { z.getInputStream(e) }) return } } }
                catch (e: org.apache.commons.compress.PasswordRequiredException) { throw Unsupported("这个 7z 有密码") } catch (e: org.apache.commons.compress.MemoryLimitException) { throw Unsupported("解开这个 7z 要的内存过多") }
            "rar" -> throw Unsupported("RAR 是没有公开写法的格式，无法读取。请先解压，或另存为 zip、7z")
            else -> plain(f, kind).use { raw ->
                val i = BufferedInputStream(raw, 1 shl 16); i.mark(1024); val head = ByteArray(512); var got = 0; while (got < 512) { val k = i.read(head, got, 512 - got); if (k < 0) break; got += k }; i.reset()
                if (!tar(head.copyOf(got))) { see(Item(f.name.substringBeforeLast('.').ifEmpty { "内容" }, -1)) { i }; return }
                val t = TarArchiveInputStream(i, "UTF-8"); while (true) { val e = t.nextEntry ?: break; on(); if (e.isFile && !see(Item(e.name.removePrefix("./"), e.size)) { t }) return } }
        }
    }
    fun list(f: File, kind: String): List<Item> = ArrayList<Item>().also { l -> walk(f, kind) { i, _ -> l.add(i) } }

    /** 流只在回调内有效。tar 等顺序容器的流由 walk 统一关闭。 */
    fun <T : Any> withEntry(f: File, kind: String, name: String, use: (Item, InputStream) -> T): T? {
        val want = name.trimStart('/').removePrefix("./")
        var result: T? = null
        walk(f, kind) { item, open ->
            if (!item.name.equals(want, true)) return@walk true
            val stream = open()
            result = if (kind == "zip" || kind == "7z") stream.use { use(item, it) } else use(item, stream)
            false
        }
        return result
    }

    /** 读一个文件的开头，最多 max 字节。返回空 = 没有这个文件。 */
    fun read(f: File, kind: String, name: String, max: Int): Pair<Item, ByteArray>? =
        withEntry(f, kind, name) { i, stream -> i to prefix(stream, max) }

    fun prefix(stream: InputStream, max: Int): ByteArray {
        val o = java.io.ByteArrayOutputStream()
        val b = ByteArray(minOf(65_536, max))
        while (o.size() < max) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("已停止")
            val k = stream.read(b, 0, minOf(b.size, max - o.size()))
            if (k < 0) break
            if (k == 0) throw Broken("条目读取没有进展")
            o.write(b, 0, k)
        }
        return o.toByteArray()
    }

    /** 挑出来写进文件夹。to 返回空就跳过。 */
    fun save(f: File, kind: String, pick: (Item) -> Boolean, to: (Item) -> File?, limit: Long): Int { var left = limit; var n = 0
        walk(f, kind) { i, open -> if (pick(i)) to(i)?.let { t -> if (n >= 2000) throw Unsupported("一次最多取 2000 个，query 写得更具体一点"); t.parentFile?.mkdirs(); val part = File(t.parentFile, "." + t.name.take(80) + ".part")
            try { val s = open(); part.outputStream().use { o -> val b = ByteArray(65_536); while (true) { val k = s.read(b); if (k < 0) break; left -= k; if (left < 0) throw Unsupported("加起来超过 ${limit / 1048576} MB，分几批取"); o.write(b, 0, k) } }
                if (kind == "zip" || kind == "7z") s.close(); if (t.exists()) t.delete(); if (!part.renameTo(t)) throw Broken("写不进去"); n++ } finally { part.delete() } }; true }
        return n }

    /** 像命令行的 hexdump：位置、十六进制、能显示的字。 */
    fun hex(b: ByteArray, at: Long): String = b.toList().chunked(16).withIndex().joinToString("\n") { (r, l) -> "%08x  ".format(at + r * 16) + l.joinToString(" ") { "%02x".format(it) }.padEnd(48) + " " + l.joinToString("") { val c = it.toInt(); if (c in 32..126) c.toChar().toString() else "." } }

    /** 认得出的常见格式，给人看的名字。认不出返回空。 */
    fun name(b: ByteArray): String = when (val k = kind(b)) { null -> when {
            starts(b, 0x53, 0x51, 0x4C, 0x69, 0x74, 0x65, 0x20) -> "SQLite 数据库"; starts(b, 0x25, 0x50, 0x44, 0x46) -> "PDF"; b.size > 11 && String(b, 4, 4, Charsets.ISO_8859_1) == "ftyp" -> "MP4 一类的视频或音频"
            starts(b, 0x49, 0x44, 0x33) || b.size > 2 && b[0] == 0xFF.toByte() && b[1].toInt() and 0xE6 == 0xE2 -> "MP3"; starts(b, 0x66, 0x4C, 0x61, 0x43) -> "FLAC"; starts(b, 0x1A, 0x45, 0xDF, 0xA3) -> "MKV / WebM"
            starts(b, 0xD0, 0xCF, 0x11, 0xE0) -> "旧版 Office 文件（doc、xls、ppt）"; starts(b, 0x64, 0x65, 0x78, 0x0A) -> "安卓代码 dex"; starts(b, 0x55, 0x6E, 0x69, 0x74, 0x79, 0x46, 0x53) -> "Unity 资源包"
            starts(b, 0, 1, 0, 0) || starts(b, 0x4F, 0x54, 0x54, 0x4F) || starts(b, 0x77, 0x4F, 0x46) -> "字体"; starts(b, 0x4D, 0x5A) -> "Windows 程序"; starts(b, 0x45, 0x58, 0x50, 0x4B) -> "EXPK 资源包（整包加密）"
            starts(b, 0x4E, 0x65, 0x6F, 0x70, 0x6C, 0x65, 0x50, 0x61, 0x63, 0x6B) -> "NeoplePack 资源包（DNF 的 .npk）"
            else -> Tex.sniff(b).let { (n, d) -> if (n in setOf("bin", "?", "txt", "json", "xml")) "" else n + if (d.isEmpty()) "" else "（$d）" } }
        else -> "$k 压缩包" }
}
