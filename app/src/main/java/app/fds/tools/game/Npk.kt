package app.fds.tools.game

import app.fds.tools.files.Src
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Adler32
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * NeoX 引擎的 NXPK 资源包（扩展名 .npk）。纯逻辑，有测试。
 * 开头 24 字节：NXPK、文件数、三个版本和模式字段、目录位置。目录每条 28 或 32 字节（名字指纹是 4 还是 8 字节），
 * 依次是：名字指纹、位置、存储大小、原始大小、存储校验、原始校验、压缩方式、加密方式。
 * 加密的内容只认出来、原样保留，不解密。
 */
internal class Npk private constructor(private val f: Src, val count: Int, val fields: IntArray, val indexAt: Long, val width: Int,
                                       val entries: List<Entry>, private val tail: ByteArray) : Closeable {
    class Entry(val id: Int, val sign: Long, val offset: Long, val stored: Long, val size: Long, val storedSum: Int, val rawSum: Int, val zip: Int, val lock: Int, val name: String?) {
        /** 处理不了的原因；空 = 能读。 */
        val problem: String? get() = when {
            lock != 0 -> "内容加密了（方式 $lock），不解密"
            zip !in ZIPS -> "不支持的压缩方式（$zip）"
            zip == 3 && !TextureCodec.ready -> "Zstandard 压缩，当前安装包未包含解压组件"
            size > MAX_ENTRY || stored > MAX_ENTRY -> "单个资源超过 ${MAX_ENTRY / 1048576} MB"
            else -> null
        }
        val zipName get() = ZIPS[zip] ?: "未知($zip)"
        val key get() = name ?: java.lang.Long.toHexString(sign).padStart(8, '0')
    }

    val length get() = f.length()
    /** 从压缩包里解出来的临时文件，关掉时删。 */
    var temp: File? = null
    override fun close() { f.close(); temp?.delete() }

    @Synchronized private fun read(at: Long, n: Int): ByteArray = ByteArray(n).also { f.seek(at); f.readFully(it) }

    /** 存在包里的样子，没有解压。 */
    fun stored(e: Entry): ByteArray = read(e.offset, e.stored.toInt())

    fun data(e: Entry): ByteArray {
        e.problem?.let { throw Unsupported("第 ${e.id} 个资源：$it") }
        val raw = stored(e)
        val out = try { unpack(e.zip, raw, e.size.toInt()) } catch (x: Unsupported) { throw x } catch (x: Exception) { throw Broken("第 ${e.id} 个资源解压失败（${e.zipName}）：${x.message}") }
        if (out.size.toLong() != e.size) throw Broken("第 ${e.id} 个资源解出来是 ${out.size} 字节，目录里写的是 ${e.size}")
        return out
    }

    /** 开头一小段，认格式用；认不出、读不了都返回空数组。 */
    fun head(e: Entry, n: Int = 160): ByteArray = try {
        if (e.problem != null || e.size == 0L) ByteArray(0)
        else unpack(e.zip, read(e.offset, minOf(e.stored, if (e.zip == 0) n.toLong() else 65_536L).toInt()), minOf(e.size, n.toLong()).toInt(), partial = true)
    } catch (_: Exception) { ByteArray(0) }

    /**
     * 校验值是怎么算的：不同游戏不一样，用包里已有的资源反推。
     * 返回空 = 一种都对不上；[Sum.NONE] = 这一栏全是 0，游戏没有用。
     */
    fun sums(): Pair<Sum?, Sum?> {
        val pool = entries.filter { it.stored in 1..4_000_000 && it.size <= 16_000_000 }
        val all = pool.filter { it.problem == null }
        // 压缩过的优先：没压缩的两栏内容一样，分不出是按哪一份算的
        val some = (all.filter { it.zip != 0 }.take(12) + all.filter { it.zip == 0 }.take(12)).mapNotNull { e -> try { Triple(e, stored(e), data(e)) } catch (_: Exception) { null } }
        fun find(first: List<Sum>, want: (Entry) -> Int): Sum? = if (entries.all { want(it) == 0 }) Sum.NONE
            else if (some.size < minOf(2, entries.size)) null else first.firstOrNull { s -> some.all { (e, z, d) -> s.of(z, d) == want(e) } }
        return find(Sum.STORED + Sum.RAW) { it.storedSum } to find(Sum.RAW + Sum.STORED) { it.rawSum }
    }

    enum class Sum(val label: String, private val onRaw: Boolean, private val calc: (ByteArray) -> Int) {
        NONE("没有使用", true, { 0 }),
        CRC_STORED("CRC32（存储内容）", false, ::crc), CRC_RAW("CRC32（原始内容）", true, ::crc),
        ADLER_STORED("Adler32（存储内容）", false, ::adler), ADLER_RAW("Adler32（原始内容）", true, ::adler),
        MURMUR_STORED("Murmur3（存储内容）", false, ::murmur), MURMUR_RAW("Murmur3（原始内容）", true, ::murmur);
        fun of(stored: ByteArray, raw: ByteArray) = calc(if (onRaw) raw else stored)
        companion object { val STORED = listOf(CRC_STORED, ADLER_STORED, MURMUR_STORED); val RAW = listOf(CRC_RAW, ADLER_RAW, MURMUR_RAW) }
    }

    class Done(val bytes: Long, val moved: Int, val storedSum: Sum?, val rawSum: Sum?, val checked: Int)

    /**
     * 换掉几个资源，另写一个新包；原包只读。没换的资源一个字节不动，位置也不变。
     * 新内容放得下就用原来的位置，放不下（或那段位置有别的资源共用）就接在数据最后面。
     * keepSums：认不出校验算法时仍然继续，旧校验值原样留着。
     */
    fun rebuild(out: File, changes: Map<Int, ByteArray>, keepSums: Boolean, stop: () -> Boolean = { false }): Done {
        for ((id, d) in changes) {
            val e = entries.getOrNull(id) ?: throw Broken("包里没有第 $id 个资源")
            e.problem?.let { throw Unsupported("第 $id 个资源无法替换：$it") }
            if (d.isEmpty() || d.size > MAX_ENTRY) throw Broken("第 $id 个资源的新内容是空的或过大")
        }
        val (zs, rs) = sums()
        if ((zs == null || rs == null) && !keepSums) throw Unsupported("无法识别这个包的校验值是怎么算的，换了内容后游戏可能不认。确定要继续就加 keep_checksums=true，旧校验值会原样留着。")
        val total = f.length(); val indexLen = count.toLong() * width
        val indexLast = indexAt + indexLen + tail.size == total
        val align = entries.filter { it.stored > 0 }.fold(4096L) { a, e -> var x = a; while (x > 1 && e.offset % x != 0L) x /= 2; x }
        val ranges = entries.filter { it.stored > 0 }.sortedBy { it.offset }
        fun shared(e: Entry) = ranges.any { it !== e && it.offset < e.offset + e.stored && e.offset < it.offset + it.stored }
        var end = if (indexLast) indexAt else total; var moved = 0
        val fresh = HashMap<Int, Entry>()
        out.parentFile?.mkdirs()
        val tmp = File(out.parentFile, "." + out.name + ".part")
        try {
            RandomAccessFile(tmp, "rw").use { w ->
                w.setLength(0)
                val buf = ByteArray(1 shl 20); var at = 0L
                while (at < end) { if (stop()) throw InterruptedException("已停止"); val n = minOf(buf.size.toLong(), end - at).toInt(); synchronized(this) { f.seek(at); f.readFully(buf, 0, n) }; w.write(buf, 0, n); at += n }
                for ((id, raw) in changes.toSortedMap()) {
                    if (stop()) throw InterruptedException("已停止")
                    val e = entries[id]; val z = pack(e.zip, raw)
                    val here = z.size <= e.stored && !shared(e)
                    val pos = if (here) e.offset else { moved++; ((end + align - 1) / align * align).also { p -> w.seek(end); w.write(ByteArray((p - end).toInt())); end = p + z.size } }
                    w.seek(pos); w.write(z); if (here) w.write(ByteArray((e.stored - z.size).toInt()))
                    fresh[id] = Entry(id, e.sign, pos, z.size.toLong(), raw.size.toLong(), zs?.of(z, raw) ?: e.storedSum, rs?.of(z, raw) ?: e.rawSum, e.zip, 0, e.name)
                }
                val index = if (indexLast) end else indexAt
                if (maxOf(end, index + indexLen) > 0xFFFFFFFFL) throw Unsupported("新包将超过 4 GB，超出该格式上限")
                val b = ByteBuffer.allocate(indexLen.toInt()).order(ByteOrder.LITTLE_ENDIAN)
                for (old in entries) { val e = fresh[old.id] ?: old
                    if (width == 32) b.putLong(e.sign) else b.putInt(e.sign.toInt())
                    b.putInt(e.offset.toInt()).putInt(e.stored.toInt()).putInt(e.size.toInt()).putInt(e.storedSum).putInt(e.rawSum).putShort(e.zip.toShort()).putShort(e.lock.toShort()) }
                w.seek(index); w.write(b.array()); if (indexLast) { w.write(tail); w.setLength(w.filePointer) }
                w.seek(20); w.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(index.toInt()).array())
                w.fd.sync()
            }
            val n = verify(tmp, changes, stop)
            if (out.exists() || !tmp.renameTo(out)) throw Broken("无法写入 ${out.name}")
            return Done(out.length(), moved, zs, rs, n)
        } finally { tmp.delete() }
    }

    /** 重新打开写好的包，逐个核对：没换的一字不差，换了的解出来就是新内容。 */
    private fun verify(made: File, changes: Map<Int, ByteArray>, stop: () -> Boolean): Int = open(made).use { n ->
        if (n.count != count || n.width != width || !n.tail.contentEquals(tail)) throw Broken("新包的目录与原包不一致")
        for (e in entries) {
            if (stop()) throw InterruptedException("已停止")
            val m = n.entries[e.id]; val new = changes[e.id]
            if (m.sign != e.sign || m.zip != e.zip || m.lock != e.lock || m.name != e.name) throw Broken("第 ${e.id} 个资源的目录信息已变更")
            if (new != null) { if (!n.data(m).contentEquals(new)) throw Broken("第 ${e.id} 个资源写进去以后读出来不一样") }
            else {
                if (m.stored != e.stored || m.size != e.size || m.storedSum != e.storedSum || m.rawSum != e.rawSum) throw Broken("第 ${e.id} 个资源不在替换范围内，但内容已变更")
                var at = 0L; while (at < e.stored) { val k = minOf(1L shl 20, e.stored - at).toInt(); if (!read(e.offset + at, k).contentEquals(n.read(m.offset + at, k))) throw Broken("第 ${e.id} 个资源不在替换范围内，但内容已变更"); at += k }
            }
        }
        entries.size
    }

    companion object {
        const val MAX_ENTRY = 256L * 1048576
        val ZIPS = mapOf(0 to "不压缩", 1 to "zlib", 2 to "LZ4", 3 to "Zstandard")

        /** 不是 NXPK 时说清楚是什么。返回空 = 是。 */
        fun refuse(head: ByteArray): String? {
            fun starts(s: String) = head.size >= s.length && s.indices.all { head[it] == s[it].code.toByte() }
            return when {
                starts("NXPK") -> null
                starts("EXPK") -> "这是 EXPK 资源包，整个目录已加密，不支持，也不解密。"
                starts("NeoplePack_Bill") -> "这是 NeoplePack 资源包（也叫 .npk，但是另一种格式，里面是 IMG 图集），暂时不支持。"
                starts("PK") -> "这是普通的 zip 压缩包，不是资源包。用 file.inspect 看，资源包在里面就写 inner。"
                starts("UnityFS") -> "这是 Unity 资源包，不支持。"
                else -> "开头不是 NXPK（是 " + head.take(4).joinToString(" ") { "%02X".format(it) } + "），无法识别该资源包。可能已整包加密，或不是资源包。"
            }
        }

        /** base、size：资源包在文件里的哪一段，不写就是整个文件。 */
        fun open(file: File, base: Long = 0, size: Long = -1): Npk {
            val f = Src(file, base, size)
            try {
                val total = f.length(); val h = ByteArray(minOf(24L, total).toInt()); f.readFully(h)
                refuse(h)?.let { throw Unsupported(it) }
                if (h.size < 24) throw Broken("文件过短，不完整")
                val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN); b.position(4)
                val count = b.int; val fields = IntArray(3) { b.int }; val at = b.int.toLong() and 0xFFFFFFFFL
                if (count !in 0..2_000_000) throw Broken("目录里写着 ${count.toLong() and 0xFFFFFFFFL} 个文件，不合理")
                if (at < 24 || at > total) throw Broken("目录位置（$at）超出文件范围，文件可能未下载完整")
                val rest = ByteArray(minOf(total - at, count * 32L + 64L * 1048576).toInt()); f.seek(at); f.readFully(rest)
                // 两种宽度都按目录实际内容核对，不靠版本字段猜
                val width = listOf(28, 32).firstOrNull { w -> count * w <= rest.size && fits(rest, w, count, total) }
                    ?: throw Unsupported(if (count * 28L > rest.size) "目录不完整，文件可能未下载完整" else "目录内容不符合已知的两种结构，可能已加密（模式字段：" + fields.joinToString("、") + "）")
                val used = count * width; val tail = rest.copyOfRange(used, rest.size)
                val names = names(tail, count)
                val r = ByteBuffer.wrap(rest).order(ByteOrder.LITTLE_ENDIAN); fun u() = r.int.toLong() and 0xFFFFFFFFL
                val list = List(count) { i ->
                    val sign = if (width == 32) r.long else u(); val o = u(); val z = u(); val n = u(); val a = r.int; val c = r.int
                    Entry(i, sign, o, z, n, a, c, r.short.toInt() and 0xFFFF, r.short.toInt() and 0xFFFF, names?.get(i))
                }
                // 目录在前、数据在后的包：目录后面那一段是资源，不是附加信息
                val last = list.none { it.stored > 0 && it.offset >= at }
                return Npk(f, count, fields, at, width, list, if (last) tail else ByteArray(0))
            } catch (e: Throwable) { f.close(); throw e }
        }

        private fun fits(rest: ByteArray, w: Int, count: Int, total: Long): Boolean {
            val b = ByteBuffer.wrap(rest).order(ByteOrder.LITTLE_ENDIAN); val s = w - 24
            for (i in 0 until count) { val p = i * w + s
                val o = b.getInt(p).toLong() and 0xFFFFFFFFL; val z = b.getInt(p + 4).toLong() and 0xFFFFFFFFL
                if (z > 0 && o < 24 || o + z > total || (b.getShort(p + 20).toInt() and 0xFFFF) > 32 || (b.getShort(p + 22).toInt() and 0xFFFF) > 32) return false }
            return true
        }

        /** 有的包在目录后面隔 16 字节附了文件名，用 0 隔开。个数对得上才算。 */
        private fun names(tail: ByteArray, count: Int): List<String>? {
            if (count == 0 || tail.size < 16 + count) return null
            val out = ArrayList<String>(count); var from = 16
            for (i in 16 until tail.size) if (tail[i] == 0.toByte()) {
                val s = String(tail, from, i - from, Charsets.UTF_8); if (s.isEmpty() || s.any { it < ' ' || it == '\uFFFD' }) return null
                out.add(s.replace('\\', '/')); from = i + 1; if (out.size == count) return out
            }
            return null
        }

        fun unpack(zip: Int, src: ByteArray, size: Int, partial: Boolean = false): ByteArray = when (zip) {
            0 -> if (partial) src.copyOf(minOf(size, src.size)) else src
            1 -> { val i = Inflater(); try { i.setInput(src); val o = ByteArray(size); var n = 0
                while (n < size) { val k = i.inflate(o, n, size - n); if (k == 0 && (i.finished() || i.needsInput() || i.needsDictionary())) break; n += k }
                if (!partial && !i.finished() && i.inflate(ByteArray(1)) > 0) throw Broken("内容比目录里写的长")
                if (n == size) o else o.copyOf(n) } finally { i.end() } }
            2 -> Lz4.unpack(src, size, partial)
            3 -> TextureCodec.unzstd(src, if (partial) size else size + 1)
            else -> throw Unsupported("不支持的压缩方式（$zip）")
        }

        fun pack(zip: Int, raw: ByteArray): ByteArray = when (zip) {
            0 -> raw
            1 -> { val d = Deflater(9); try { d.setInput(raw); d.finish(); val o = java.io.ByteArrayOutputStream(raw.size / 2 + 64); val b = ByteArray(65536); while (!d.finished()) o.write(b, 0, d.deflate(b)); o.toByteArray() } finally { d.end() } }
            2 -> Lz4.pack(raw)
            3 -> TextureCodec.zstd(raw)
            else -> throw Unsupported("不支持的压缩方式（$zip）")
        }

        private fun crc(b: ByteArray) = CRC32().apply { update(b) }.value.toInt()
        private fun adler(b: ByteArray) = Adler32().apply { update(b) }.value.toInt()
        internal fun murmur(d: ByteArray): Int {
            var h = 0; val b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
            fun mix(k: Int) = Integer.rotateLeft(k * -0x3361d2af, 15) * 0x1b873593
            while (b.remaining() >= 4) h = Integer.rotateLeft(h xor mix(b.int), 13) * 5 - 0x19ab949c
            var k = 0; for (i in d.size - 1 downTo d.size / 4 * 4) k = (k shl 8) or (d[i].toInt() and 255)
            if (d.size % 4 != 0) h = h xor mix(k)
            h = h xor d.size; h = (h xor (h ushr 16)) * -0x7a143595; h = (h xor (h ushr 13)) * -0x3d4d51cb
            return h xor (h ushr 16)
        }
    }
}

/** LZ4 的裸数据块（没有外面那层文件头）。 */
internal object Lz4 {
    fun unpack(src: ByteArray, size: Int, partial: Boolean = false): ByteArray {
        val out = ByteArray(size); var i = 0; var o = 0
        fun u(): Int { if (i >= src.size) throw Broken("LZ4 数据不完整"); return src[i++].toInt() and 255 }
        fun more(n: Int): Int { var t = n; if (n == 15) { var x: Int; do { x = u(); t += x; if (t < 0) throw Broken("LZ4 数据不对") } while (x == 255) }; return t }
        try {
            while (i < src.size) {
                val token = u(); val lit = more(token ushr 4)
                if (partial && o + lit >= size) { val n = minOf(size - o, src.size - i); System.arraycopy(src, i, out, o, n); return if (o + n == size) out else out.copyOf(o + n) }
                if (lit > src.size - i || lit > size - o) throw Broken("LZ4 数据不对")
                System.arraycopy(src, i, out, o, lit); i += lit; o += lit
                if (i == src.size) break
                val back = u() or (u() shl 8); var len = more(token and 15) + 4
                if (back == 0 || back > o) throw Broken("LZ4 数据不对")
                if (len > size - o) { if (!partial) throw Broken("LZ4 数据不对"); len = size - o }
                repeat(len) { out[o] = out[o - back]; o++ }
                if (partial && o == size) return out
            }
        } catch (e: Broken) { if (partial) return out.copyOf(o) else throw e }
        return if (o == size) out else out.copyOf(o)
    }

    fun pack(d: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(d.size / 2 + 32); val table = IntArray(1 shl 16) { -1 }; var from = 0; var i = 0
        fun u4(p: Int) = (d[p].toInt() and 255) or ((d[p + 1].toInt() and 255) shl 8) or ((d[p + 2].toInt() and 255) shl 16) or (d[p + 3].toInt() shl 24)
        fun rest(n: Int) { var x = n - 15; while (x >= 255) { out.write(255); x -= 255 }; out.write(x) }
        fun put(lit: Int, len: Int, back: Int) {
            val m = len - 4; out.write((minOf(lit, 15) shl 4) or (if (back == 0) 0 else minOf(m, 15))); if (lit >= 15) rest(lit); out.write(d, from, lit)
            if (back != 0) { out.write(back and 255); out.write(back ushr 8); if (m >= 15) rest(m) }
        }
        // 规定：最后 5 个字节必须原样写，最后一次重复不能从倒数 12 字节以内开始
        while (i < d.size - 12) {
            val v = u4(i); val h = (v * -0x61c88647) ushr 16; val p = table[h]; table[h] = i
            if (p >= 0 && i - p <= 65535 && u4(p) == v) { var n = 4; while (i + n < d.size - 5 && d[p + n] == d[i + n]) n++; put(i - from, n, i - p); i += n; from = i } else i++
        }
        put(d.size - from, 4, 0)
        return out.toByteArray()
    }
}
