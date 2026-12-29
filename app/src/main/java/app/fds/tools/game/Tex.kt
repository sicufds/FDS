package app.fds.tools.game

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater

/** 像素格式。vk = Vulkan 编号，gl = KTX1 里的 glInternalFormat；bw×bh 像素存成 bytes 字节。 */
internal class Fmt(val name: String, val vk: Int, val gl: Int, val bw: Int, val bh: Int, val bytes: Int, val alpha: Boolean, val kind: Kind, val srgb: Boolean = false) {
    enum class Kind { RAW, ETC, ASTC, BC, OTHER }
    val decodes get() = kind == Kind.RAW || kind == Kind.ASTC || kind != Kind.OTHER && vk in DECODE
    val encodes get() = kind == Kind.RAW || kind == Kind.ASTC || kind != Kind.OTHER && vk in ENCODE
    val label get() = name + if (srgb) " sRGB" else ""
    fun size(w: Int, h: Int): Long = (w + bw - 1L) / bw * ((h + bh - 1L) / bh) * bytes
    /** KTX1 里没压缩的格式每行补齐到 4 字节。 */
    fun row1(w: Int) = if (kind == Kind.RAW) (w * bytes + 3) / 4 * 4 else 0

    companion object {
        private val ENCODE = setOf(147, 148, 151, 152, 153, 155, 131, 132, 133, 134, 137, 138, 139, 141, 145, 146)
        private val DECODE = ENCODE + setOf(149, 150)
        private val BLOCKS = listOf(4 to 4, 5 to 4, 5 to 5, 6 to 5, 6 to 6, 8 to 5, 8 to 6, 8 to 8, 10 to 5, 10 to 6, 10 to 8, 10 to 10, 12 to 10, 12 to 12)
        val ALL: List<Fmt> = buildList {
            fun raw(n: String, vk: Int, gl: Int, bytes: Int, a: Boolean, s: Boolean = false) = add(Fmt(n, vk, gl, 1, 1, bytes, a, Kind.RAW, s))
            raw("RGBA8", 37, 0x8058, 4, true); raw("RGBA8", 43, 0x8C43, 4, true, true); raw("BGRA8", 44, 0x93A1, 4, true); raw("BGRA8", 50, 0, 4, true, true)
            raw("RGB8", 23, 0x8051, 3, false); raw("RGB8", 29, 0x8C41, 3, false, true)
            raw("R8", 9, 0x8229, 1, false); raw("RG8", 16, 0x822B, 2, false)
            raw("RGB565", 4, 0x8D62, 2, false); raw("RGBA4444", 2, 0x8056, 2, true); raw("RGB5A1", 6, 0x8057, 2, true)
            // 只在 KTX1 和 DDS 里有
            raw("L8", 0, 0x8040, 1, false); raw("LA8", 0, 0x8045, 2, true); raw("A8", 0, 0x803C, 1, true)
            fun etc(n: String, vk: Int, gl: Int, b: Int, a: Boolean, s: Boolean = false) = add(Fmt(n, vk, gl, 4, 4, b, a, Kind.ETC, s))
            etc("ETC2_RGB8", 147, 0x9274, 8, false); etc("ETC1_RGB8", 147, 0x8D64, 8, false); etc("ETC2_RGB8", 148, 0x9275, 8, false, true)
            etc("ETC2_RGB8A1", 149, 0x9276, 8, true); etc("ETC2_RGB8A1", 150, 0x9277, 8, true, true)
            etc("ETC2_RGBA8", 151, 0x9278, 16, true); etc("ETC2_RGBA8", 152, 0x9279, 16, true, true)
            etc("EAC_R11", 153, 0x9270, 8, false); etc("EAC_R11_SNORM", 154, 0x9271, 8, false); etc("EAC_RG11", 155, 0x9272, 16, false); etc("EAC_RG11_SNORM", 156, 0x9273, 16, false)
            BLOCKS.forEachIndexed { i, (w, h) ->
                add(Fmt("ASTC_${w}x$h", 157 + 2 * i, 0x93B0 + i, w, h, 16, true, Kind.ASTC)); add(Fmt("ASTC_${w}x$h", 158 + 2 * i, 0x93D0 + i, w, h, 16, true, Kind.ASTC, true)) }
            fun bc(n: String, vk: Int, gl: Int, b: Int, a: Boolean, s: Boolean = false) = add(Fmt(n, vk, gl, 4, 4, b, a, Kind.BC, s))
            bc("BC1_RGB", 131, 0x83F0, 8, false); bc("BC1_RGB", 132, 0x8C4C, 8, false, true); bc("BC1_RGBA", 133, 0x83F1, 8, true); bc("BC1_RGBA", 134, 0x8C4D, 8, true, true)
            bc("BC2", 135, 0x83F2, 16, true); bc("BC2", 136, 0x8C4E, 16, true, true); bc("BC3", 137, 0x83F3, 16, true); bc("BC3", 138, 0x8C4F, 16, true, true)
            bc("BC4", 139, 0x8DBB, 8, false); bc("BC4_SNORM", 140, 0x8DBC, 8, false); bc("BC5", 141, 0x8DBD, 16, false); bc("BC5_SNORM", 142, 0x8DBE, 16, false)
            bc("BC6H", 143, 0x8E8F, 16, false); bc("BC6H_SIGNED", 144, 0x8E8E, 16, false); bc("BC7", 145, 0x8E8C, 16, true); bc("BC7", 146, 0x8E8D, 16, true, true)
            // 认得出名字，不能转换
            fun other(n: String, vk: Int, gl: Int, bw: Int, bh: Int, b: Int, a: Boolean) = add(Fmt(n, vk, gl, bw, bh, b, a, Kind.OTHER))
            other("PVRTC1_4BPP_RGB", 0, 0x8C00, 4, 4, 8, false); other("PVRTC1_2BPP_RGB", 0, 0x8C01, 8, 4, 8, false)
            other("PVRTC1_4BPP_RGBA", 1000054001, 0x8C02, 4, 4, 8, true); other("PVRTC1_2BPP_RGBA", 1000054000, 0x8C03, 8, 4, 8, true)
            other("ATC_RGB", 0, 0x8C92, 4, 4, 8, false); other("ATC_RGBA_EXPLICIT", 0, 0x8C93, 4, 4, 16, true); other("ATC_RGBA_INTERPOLATED", 0, 0x87EE, 4, 4, 16, true)
            other("R16F", 76, 0x822D, 1, 1, 2, false); other("RG16F", 83, 0x822F, 1, 1, 4, false); other("RGBA16F", 97, 0x881A, 1, 1, 8, true); other("RGBA32F", 109, 0x8814, 1, 1, 16, true); other("RGB10A2", 64, 0x8059, 1, 1, 4, true); other("R11G11B10F", 122, 0x8C3A, 1, 1, 4, false)
        }
        fun vk(n: Int) = ALL.firstOrNull { n != 0 && it.vk == n }
        /** 旧文件里没压缩的贴图，glInternalFormat 常常只写 GL_RGBA 这种不带位数的，要连 format、type 一起看。 */
        fun gl(internal: Int, format: Int, type: Int): Fmt? = ALL.firstOrNull { it.gl == internal && internal != 0 && (it.kind != Kind.RAW || type in setOf(0x1401, 0x8363, 0x8033, 0x8034)) } ?: when (type) {
            0x1401 -> when (format) { 0x1908 -> "RGBA8"; 0x1907 -> "RGB8"; 0x1903 -> "R8"; 0x8227 -> "RG8"; 0x1909 -> "L8"; 0x190A -> "LA8"; 0x1906 -> "A8"; 0x80E1 -> "BGRA8"; else -> null }
            0x8363 -> "RGB565"; 0x8033 -> "RGBA4444"; 0x8034 -> "RGB5A1"; else -> null
        }?.let { n -> ALL.first { it.name == n } }
        /** 用户写的名字：不分大小写，横杠空格下划线一样看待；结尾的 srgb 单独算。 */
        fun named(s: String): Fmt? { fun k(x: String) = x.lowercase().filter { it.isLetterOrDigit() }
            val want = k(s); val srgb = want.endsWith("srgb") && want != "srgb"; val n = if (srgb) want.removeSuffix("srgb") else want
            return ALL.firstOrNull { k(it.name) == n && it.srgb == srgb } }
    }
}

/** 一张图的像素，按 R G B A 各一字节，从上到下（和文件里的行序一致，不翻转）。 */
internal class Pixels(val w: Int, val h: Int, val rgba: ByteArray) {
    val transparent: Boolean by lazy { var i = 3; while (i < rgba.size) { if (rgba[i] != (-1).toByte()) return@lazy true; i += 4 }; false }

    /** 下一级缩小图。按透明度加权，透明边缘不会带出黑边。 */
    fun half(): Pixels {
        val nw = maxOf(1, w / 2); val nh = maxOf(1, h / 2); val o = ByteArray(nw * nh * 4)
        fun p(x: Int, y: Int, c: Int) = rgba[(minOf(y, h - 1) * w + minOf(x, w - 1)) * 4 + c].toInt() and 255
        for (y in 0 until nh) for (x in 0 until nw) {
            var a = 0; val s = IntArray(3); val plain = IntArray(3)
            for (j in 0..1) for (i in 0..1) { val px = x * 2 + i; val py = y * 2 + j; val k = p(px, py, 3); a += k; for (c in 0..2) { val v = p(px, py, c); s[c] += v * k; plain[c] += v } }
            val at = (y * nw + x) * 4
            for (c in 0..2) o[at + c] = (if (a == 0) (plain[c] + 2) / 4 else (s[c] + a / 2) / a).toByte()
            o[at + 3] = ((a + 2) / 4).toByte()
        }
        return Pixels(nw, nh, o)
    }
}

/** 贴图文件：KTX1、KTX2、DDS、PNG。纯逻辑，编解码交给 [TextureCodec]。 */
internal class Tex private constructor(val container: String, val raw: ByteArray, val fmt: Fmt?, val formatName: String, val w: Int, val h: Int, val depth: Int, val layers: Int, val faces: Int, val levels: Int,
                                       private val at: LongArray, private val len: LongArray, private val unpacked: LongArray, val scheme: Int, val meta: Map<String, String>, val mipGen: Boolean, private val order: ByteOrder, val hasAlpha: Boolean?) {
    val universal get() = scheme == 1 || uastc
    private var uastc = false
    fun wide(l: Int) = maxOf(1, w shr l)
    fun high(l: Int) = maxOf(1, h shr l)
    val compression get() = when {
        container == "PNG" -> "PNG（无损）"
        scheme == 1 -> "Basis Universal ETC1S"; uastc -> "Basis Universal UASTC"
        fmt == null -> "未知"; fmt.kind == Fmt.Kind.RAW -> "不压缩"; else -> fmt.kind.name.let { if (it == "OTHER") fmt.name.substringBefore('_') else it }
    }

    /** 不能转成 PNG 的原因；空 = 可以。 */
    val noDecode: String? get() = when {
        container == "PNG" -> null
        depth > 1 -> "三维贴图不能转成一张图"
        universal -> if (TextureCodec.ready) null else TextureCodec.MISSING
        fmt == null -> "没见过的像素格式：$formatName"
        !fmt.decodes -> "认得出是 ${fmt.label}，但没有解码器"
        scheme != 0 && !TextureCodec.ready || fmt.kind != Fmt.Kind.RAW && !TextureCodec.ready -> TextureCodec.MISSING
        else -> null
    }
    /** 不能照它的参数重新编码的原因；空 = 可以。 */
    val noEncode: String? get() = when {
        container !in setOf("KTX1", "KTX2") -> "只能照 KTX 贴图的参数编码，这是 $container"
        universal -> "$compression 是给所有显卡通用的中间格式，暂时不能重新编码"
        fmt == null -> "没见过的像素格式：$formatName"
        depth > 1 || layers > 1 || faces > 1 -> "三维、数组、立方体贴图暂时不能重新编码"
        order == ByteOrder.BIG_ENDIAN -> "高位在前的 KTX 只能读，不能写"
        !fmt.encodes -> "认得出是 ${fmt.label}，但没有编码器"
        (fmt.kind != Fmt.Kind.RAW || scheme != 0) && !TextureCodec.ready -> TextureCodec.MISSING
        else -> null
    }

    private fun level(l: Int): ByteArray {
        val b = raw.copyOfRange(at[l].toInt(), (at[l] + len[l]).toInt())
        return when (scheme) {
            0 -> b
            2 -> TextureCodec.unzstd(b, unpacked[l].toInt())
            3 -> Npk.unpack(1, b, unpacked[l].toInt())
            else -> throw Unsupported("没见过的整体压缩方式（$scheme）")
        }.also { if (it.size.toLong() != unpacked[l]) throw Broken("第 $l 级的数据不完整") }
    }

    fun pixels(l: Int = 0, layer: Int = 0, face: Int = 0): Pixels {
        if (container == "PNG") return Png.read(raw)
        noDecode?.let { throw Unsupported(it) }
        if (l !in 0 until levels || layer !in 0 until layers || face !in 0 until faces) throw Broken("没有这一张：共 $levels 级、$layers 层、$faces 面")
        val x = wide(l); val y = high(l)
        if (x.toLong() * y > MAX_PIXELS) throw Unsupported("贴图过大（${x}×$y）")
        if (universal) return Pixels(x, y, TextureCodec.basis(raw, l, layer, face))
        val f = fmt!!; val all = level(l)
        val row = if (container == "KTX1") f.row1(x) else x * f.bytes
        val one = if (f.kind == Fmt.Kind.RAW) row.toLong() * y else f.size(x, y)
        // KTX1 的立方体每一面补齐到 4 字节，这里的格式本来就是 4 的倍数
        val from = one * (layer * faces + face)
        if (from + one > all.size) throw Broken("第 $l 级的数据不完整")
        val b = all.copyOfRange(from.toInt(), (from + one).toInt())
        return Pixels(x, y, if (f.kind == Fmt.Kind.RAW) fromRaw(f, b, x, y, row) else TextureCodec.decode(f.vk, x, y, b))
    }

    companion object {
        const val MAX_PIXELS = 8192L * 8192
        private val K1 = byteArrayOf(0xAB.toByte(), 0x4B, 0x54, 0x58, 0x20, 0x31, 0x31, 0xBB.toByte(), 13, 10, 26, 10)
        private val K2 = byteArrayOf(0xAB.toByte(), 0x4B, 0x54, 0x58, 0x20, 0x32, 0x30, 0xBB.toByte(), 13, 10, 26, 10)
        private fun starts(b: ByteArray, m: ByteArray) = b.size >= m.size && m.indices.all { b[it] == m[it] }
        private fun starts(b: ByteArray, s: String) = starts(b, s.toByteArray(Charsets.ISO_8859_1))

        /** 从开头认资源是什么格式。返回（格式，说明）。 */
        fun sniff(b: ByteArray): Pair<String, String> = when {
            b.isEmpty() -> "?" to ""
            starts(b, K1) || starts(b, K2) -> "ktx" to brief(b); starts(b, Png.MAGIC) -> "png" to brief(b); starts(b, "DDS ") -> "dds" to brief(b)
            b.size > 3 && starts(b, "\u00FF\u00D8\u00FF") -> "jpg" to ""; starts(b, "PVR\u0003") -> "pvr" to ""; starts(b, "PKM ") -> "pkm" to ""
            starts(b, "\u0013\u00AB\u00A1\u005C") -> "astc" to ""; starts(b, "RIFF") -> (if (b.size > 11 && String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP") "webp" else "wav") to ""
            starts(b, "BKHD") -> "bnk" to "音频库"; starts(b, "OggS") -> "ogg" to ""; starts(b, "FSB5") -> "fsb" to "音频库"
            starts(b, "\u0034\u0080\u00C8\u00BB") -> "mesh" to "NeoX 模型"; starts(b, "RGIS") -> "gis" to "NeoX 场景"; starts(b, "NTRK") -> "ntrk" to "NeoX 动画"; starts(b, "\u00C1\u0059\u0041\u000D") -> "neox" to "NeoX 二进制"
            starts(b, "\u001BLua") || starts(b, "\u001BLJ") -> "luac" to "编译过的 Lua"; starts(b, "glTF") -> "glb" to ""; starts(b, "PK\u0003\u0004") -> "zip" to ""; starts(b, "NXPK") -> "npk" to "里面还有一个资源包"
            starts(b, "\u007FELF") -> "elf" to ""; starts(b, "<?xml") || b[0] == '<'.code.toByte() -> "xml" to ""; b[0] == '{'.code.toByte() || b[0] == '['.code.toByte() -> "json" to ""
            b.none { it in 0..8 || it in 14..31 } -> "txt" to ""
            else -> "bin" to ""
        }
        private fun brief(b: ByteArray): String = try { parse(b, headOnly = true).let { "${it.w}×${it.h} ${it.formatName}" + if (it.levels > 1) " ${it.levels} 级" else "" } } catch (_: Exception) { "" }

        fun parse(b: ByteArray, headOnly: Boolean = false): Tex = when {
            starts(b, K1) -> ktx1(b, headOnly); starts(b, K2) -> ktx2(b, headOnly); starts(b, "DDS ") -> dds(b, headOnly); starts(b, Png.MAGIC) -> png(b)
            else -> throw Unsupported("这里能看的贴图是 KTX、KTX2、DDS、PNG，这个文件" + sniff(b).first.let { if (it == "bin" || it == "?") "无法识别是什么" else "像是 $it" })
        }

        private fun size(w: Int, h: Int) { if (w !in 1..65536 || h !in 0..65536) throw Broken("宽高不合理：$w×$h") }
        private fun meta(b: ByteArray, from: Int, n: Int, o: ByteOrder): Map<String, String> {
            val m = LinkedHashMap<String, String>(); val r = ByteBuffer.wrap(b).order(o); var p = from; val end = from + n
            while (p + 4 <= end && m.size < 50) { val k = r.getInt(p); p += 4; if (k <= 0 || k > end - p) break
                val z = (p until p + k).firstOrNull { b[it] == 0.toByte() } ?: break
                val v = String(b, z + 1, p + k - z - 1, Charsets.UTF_8).trimEnd('\u0000')
                m[String(b, p, z - p, Charsets.UTF_8)] = if (v.any { it < ' ' && it != '\n' }) "（${p + k - z - 1} 字节）" else v.take(200)
                p += (k + 3) / 4 * 4 }
            return m
        }

        private fun ktx1(b: ByteArray, head: Boolean): Tex {
            if (b.size < 64) throw Broken("KTX 文件头不完整")
            val r = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN); val o = when (r.getInt(12)) { 0x04030201 -> ByteOrder.LITTLE_ENDIAN; 0x01020304 -> ByteOrder.BIG_ENDIAN; else -> throw Broken("KTX 的字节序标记不对") }; r.order(o)
            val type = r.getInt(16); val format = r.getInt(24); val internal = r.getInt(28); val base = r.getInt(32)
            val w = r.getInt(36); val h = maxOf(1, r.getInt(40)); size(w, h); val d = maxOf(1, r.getInt(44)); val layers = maxOf(1, r.getInt(48)); val faces = r.getInt(52); val lv = r.getInt(56); val kv = r.getInt(60)
            if (faces !in setOf(1, 6) || lv !in 0..17 || layers > 4096 || d > 4096 || kv < 0) throw Broken("KTX 文件头中的数字不合理")
            val f = Fmt.gl(internal, format, if (type == 0) 0x1401 else type); val n = maxOf(1, lv); val at = LongArray(n); val len = LongArray(n)
            if (!head) { if (kv > b.size - 64) throw Broken("KTX 不完整"); var p = 64L + kv
                for (l in 0 until n) { if (p + 4 > b.size) throw Broken("KTX 不完整：缺第 $l 级"); val s = r.getInt(p.toInt()).toLong() and 0xFFFFFFFFL
                    // 不是数组的立方体，这里写的是一面的大小
                    val sum = if (faces == 6 && r.getInt(48) == 0) (s + 3) / 4 * 4 * 6 else s
                    at[l] = p + 4; len[l] = sum; if (at[l] + sum > b.size) throw Broken("KTX 不完整：第 $l 级差 ${at[l] + sum - b.size} 字节"); p += 4 + (sum + 3) / 4 * 4 } }
            return Tex("KTX1", b, f, f?.label ?: "0x" + Integer.toHexString(internal).uppercase(), w, h, d, layers, faces, n, at, len, len, 0, if (head) emptyMap() else meta(b, 64, kv, o), lv == 0, o, f?.alpha ?: (base == 0x1908))
        }

        private fun ktx2(b: ByteArray, head: Boolean): Tex {
            if (b.size < 80) throw Broken("KTX2 文件头不完整")
            val r = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN); val vk = r.getInt(12)
            val w = r.getInt(20); val h = maxOf(1, r.getInt(24)); size(w, h); val d = maxOf(1, r.getInt(28)); val layers = maxOf(1, r.getInt(32)); val faces = r.getInt(36); val lv = r.getInt(40); val scheme = r.getInt(44)
            if (faces !in setOf(1, 6) || lv !in 0..17 || layers > 4096 || d > 4096) throw Broken("KTX2 文件头中的数字不合理")
            val n = maxOf(1, lv); val at = LongArray(n); val len = LongArray(n); val full = LongArray(n); val f = Fmt.vk(vk)
            val dfd = r.getInt(48); val dl = r.getInt(52)
            // 数据格式描述里的颜色模型：163 = ETC1S，166 = UASTC
            val model = if (vk == 0 && dfd >= 80 && dl >= 16 && dfd + 13L <= b.size) b[dfd + 12].toInt() and 255 else 0
            if (!head) { if (80L + 24 * n > b.size) throw Broken("KTX2 不完整")
                for (l in 0 until n) { at[l] = r.getLong(80 + 24 * l); len[l] = r.getLong(88 + 24 * l); full[l] = r.getLong(96 + 24 * l).let { if (scheme == 0) len[l] else it }
                    if (at[l] < 0 || len[l] < 0 || at[l] > b.size || len[l] > b.size - at[l]) throw Broken("KTX2 不完整：缺第 $l 级"); if (scheme != 1 && full[l] !in 0..1_100_000_000L) throw Broken("KTX2 第 $l 级的大小不合理") } }
            val name = f?.label ?: when (model) { 163 -> "ETC1S"; 166 -> "UASTC"; else -> "VkFormat $vk" }
            val alpha = f?.alpha ?: if (model == 0) null else dl >= 60
            return Tex("KTX2", b, f, name, w, h, d, layers, faces, n, at, len, full, scheme, if (head) emptyMap() else r.getInt(56).let { k -> val kl = r.getInt(60); if (k >= 80 && kl > 0 && k.toLong() + kl <= b.size) meta(b, k, kl, ByteOrder.LITTLE_ENDIAN) else emptyMap() }, lv == 0, ByteOrder.LITTLE_ENDIAN, alpha)
                .also { it.uastc = model == 166 }
        }

        private fun dds(b: ByteArray, head: Boolean): Tex {
            if (b.size < 128) throw Broken("DDS 文件头不完整")
            val r = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN); val h = r.getInt(12); val w = r.getInt(16); size(w, h); val n = r.getInt(28).coerceIn(1, 17)
            val pf = r.getInt(80); val four = String(b, 84, 4, Charsets.ISO_8859_1); val bits = r.getInt(88); val red = r.getInt(92); val cube = r.getInt(112) and 0x200 != 0
            val dx = pf and 4 != 0 && four == "DX10"; if (dx && b.size < 148) throw Broken("DDS 文件头不完整")
            val dxgi = if (dx) r.getInt(128) else 0
            val f = if (dx) Fmt.vk(mapOf(28 to 37, 29 to 43, 87 to 44, 91 to 50, 61 to 9, 49 to 16, 71 to 133, 72 to 134, 74 to 135, 75 to 136, 77 to 137, 78 to 138, 80 to 139, 81 to 140, 83 to 141, 84 to 142, 95 to 143, 96 to 144, 98 to 145, 99 to 146, 10 to 97)[dxgi] ?: 0)
                else if (pf and 4 != 0) when (four) { "DXT1" -> Fmt.vk(133); "DXT2", "DXT3" -> Fmt.vk(135); "DXT4", "DXT5" -> Fmt.vk(137); "ATI1", "BC4U" -> Fmt.vk(139); "ATI2", "BC5U" -> Fmt.vk(141); else -> null }
                else when (bits) { 32 -> Fmt.vk(if (red == 0xFF) 37 else 44); 24 -> if (red == 0xFF) Fmt.vk(23) else null; 16 -> if (red == 0xF800) Fmt.vk(4) else null; 8 -> Fmt.named("L8"); else -> null }
            var p = if (dx) 148L else 128L; val at = LongArray(n); val len = LongArray(n); val faces = if (cube) 6 else 1; val volume = r.getInt(112) and 0x200000 != 0
            // 立方体按面存放，这里只读第一面
            if (!head && f != null) for (l in 0 until n) { val s = f.size(maxOf(1, w shr l), maxOf(1, h shr l)); at[l] = p; len[l] = s; if (p + s > b.size) throw Broken("DDS 不完整：缺第 $l 级"); p += s }
            val name = f?.label ?: if (dx) "DXGI $dxgi" else if (pf and 4 != 0) four else "$bits 位"
            return Tex("DDS", b, f, name + if (cube) "（立方体，只读第一面）" else "", w, h, if (volume) maxOf(1, r.getInt(24)) else 1, 1, 1, n, at, len, len, 0, if (faces == 6) mapOf("cubemap" to "6") else emptyMap(), false, ByteOrder.LITTLE_ENDIAN, if (pf and 4 == 0 && f?.bytes == 4) pf and 1 != 0 else f?.alpha)
        }

        private fun png(b: ByteArray): Tex { val i = Png.info(b)
            return Tex("PNG", b, null, i.name, i.w, i.h, 1, 1, 1, 1, LongArray(1), LongArray(1), LongArray(1), 0, emptyMap(), false, ByteOrder.BIG_ENDIAN, i.alpha) }

        private fun fromRaw(f: Fmt, b: ByteArray, w: Int, h: Int, row: Int): ByteArray {
            val o = ByteArray(w * h * 4); fun u(i: Int) = b[i].toInt() and 255
            for (y in 0 until h) for (x in 0 until w) {
                val s = y * row + x * f.bytes; val d = (y * w + x) * 4; fun put(r: Int, g: Int, bl: Int, a: Int) { o[d] = r.toByte(); o[d + 1] = g.toByte(); o[d + 2] = bl.toByte(); o[d + 3] = a.toByte() }
                val v = if (f.bytes == 2) u(s) or (u(s + 1) shl 8) else 0
                when (f.name) {
                    "RGBA8" -> put(u(s), u(s + 1), u(s + 2), u(s + 3)); "BGRA8" -> put(u(s + 2), u(s + 1), u(s), u(s + 3)); "RGB8" -> put(u(s), u(s + 1), u(s + 2), 255)
                    "R8" -> put(u(s), 0, 0, 255); "RG8" -> put(u(s), u(s + 1), 0, 255); "L8" -> put(u(s), u(s), u(s), 255); "LA8" -> put(u(s), u(s), u(s), u(s + 1)); "A8" -> put(0, 0, 0, u(s))
                    "RGB565" -> put(up(v ushr 11, 5), up(v ushr 5, 6), up(v, 5), 255); "RGBA4444" -> put(up(v ushr 12, 4), up(v ushr 8, 4), up(v ushr 4, 4), up(v, 4))
                    "RGB5A1" -> put(up(v ushr 11, 5), up(v ushr 6, 5), up(v ushr 1, 5), (v and 1) * 255)
                }
            }
            return o
        }
        private fun up(v: Int, bits: Int): Int { val m = (1 shl bits) - 1; return ((v and m) * 255 + m / 2) / m }
        private fun toRaw(f: Fmt, p: Pixels, row: Int): ByteArray {
            val o = ByteArray(row * p.h); fun down(v: Int, bits: Int) = (v * ((1 shl bits) - 1) + 127) / 255
            for (y in 0 until p.h) for (x in 0 until p.w) {
                val s = (y * p.w + x) * 4; val d = y * row + x * f.bytes
                fun c(i: Int) = p.rgba[s + i].toInt() and 255
                fun w(vararg v: Int) { for (i in v.indices) o[d + i] = v[i].toByte() }
                fun two(v: Int) = w(v and 255, v ushr 8)
                when (f.name) {
                    "RGBA8" -> w(c(0), c(1), c(2), c(3)); "BGRA8" -> w(c(2), c(1), c(0), c(3)); "RGB8" -> w(c(0), c(1), c(2)); "R8" -> w(c(0)); "RG8" -> w(c(0), c(1))
                    "L8" -> w((c(0) * 77 + c(1) * 151 + c(2) * 28) shr 8); "LA8" -> w((c(0) * 77 + c(1) * 151 + c(2) * 28) shr 8, c(3)); "A8" -> w(c(3))
                    "RGB565" -> two((down(c(0), 5) shl 11) or (down(c(1), 6) shl 5) or down(c(2), 5)); "RGBA4444" -> two((down(c(0), 4) shl 12) or (down(c(1), 4) shl 8) or (down(c(2), 4) shl 4) or down(c(3), 4))
                    "RGB5A1" -> two((down(c(0), 5) shl 11) or (down(c(1), 5) shl 6) or (down(c(2), 5) shl 1) or (if (c(3) >= 128) 1 else 0))
                }
            }
            return o
        }

        /** 从大到小编出 n 级。 */
        private fun chain(f: Fmt, p: Pixels, n: Int, ktx1: Boolean, quality: Int): List<ByteArray> {
            if (p.w.toLong() * p.h > MAX_PIXELS) throw Unsupported("图过大（${p.w}×${p.h}）")
            if (!f.encodes) throw Unsupported("没有 ${f.label} 的编码器")
            if (p.transparent && f.name == "BC1_RGBA") throw Unsupported("BC1 在这里只能存不透明的图，这张图有透明的地方")
            val out = ArrayList<ByteArray>(); var x = p
            for (l in 0 until n) { if (l > 0) x = x.half()
                val b = if (f.kind == Fmt.Kind.RAW) toRaw(f, x, if (ktx1) f.row1(x.w) else x.w * f.bytes) else TextureCodec.encode(f.vk, x.w, x.h, x.rgba, quality)
                if (f.kind != Fmt.Kind.RAW && b.size.toLong() != f.size(x.w, x.h)) throw Broken("编码出来的大小不对"); out.add(b) }
            return out
        }
        fun fullChain(w: Int, h: Int) = 32 - Integer.numberOfLeadingZeros(maxOf(w, h))

        /** 照原贴图的全部参数编码：像素格式、级数、附加信息、整体压缩都和原来一样。 */
        fun like(old: Tex, p: Pixels, quality: Int): ByteArray {
            old.noEncode?.let { throw Unsupported(it) }
            if (p.w != old.w || p.h != old.h) throw Unsupported("尺寸不一样：原贴图是 ${old.w}×${old.h}，这张图是 ${p.w}×${p.h}。先把图改成一样大")
            val f = old.fmt!!; val one = old.container == "KTX1"; val list = chain(f, p, old.levels, one, quality)
            if (one) { val kv = ByteBuffer.wrap(old.raw).order(ByteOrder.LITTLE_ENDIAN).getInt(60); return ktx1(old.raw.copyOf(64 + kv), list) }
            // KTX2：开头到第一段像素之前的内容（格式描述、附加信息）照抄，只改每一级的位置和大小
            val z = when (old.scheme) { 0 -> list; 2 -> list.map(TextureCodec::zstd); 3 -> list.map { Npk.pack(1, it) }; else -> throw Unsupported("没见过的整体压缩方式") }
            val start = old.at.min().toInt(); val o = ByteArrayOutputStream(); o.write(old.raw, 0, start); val at = LongArray(list.size)
            val align = if (old.scheme != 0) 1 else { var a = f.bytes; while (a % 4 != 0) a += f.bytes; a }
            for (l in list.indices.reversed()) { while (o.size() % align != 0) o.write(0); at[l] = o.size().toLong(); o.write(z[l]) }   // 规定小的在前面
            return o.toByteArray().also { b -> val w = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN); for (l in list.indices) { w.putLong(80 + 24 * l, at[l]); w.putLong(88 + 24 * l, z[l].size.toLong()); w.putLong(96 + 24 * l, list[l].size.toLong()) } }
        }

        /** 没有原贴图可照时，按给出的格式新建。 */
        fun fresh(f: Fmt, p: Pixels, levels: Int, two: Boolean, quality: Int): ByteArray {
            if (two && f.vk == 0) throw Unsupported("KTX2 里没有 ${f.label} 这种格式")
            if (!two && f.gl == 0) throw Unsupported("KTX1 里没有 ${f.label} 这种格式")
            val list = chain(f, p, levels, !two, quality)
            if (two) return TextureCodec.ktx2(f.vk, p.w, p.h, list)
            val raw = mapOf("RGBA8" to (0x1908 to 0x1401), "BGRA8" to (0x80E1 to 0x1401), "RGB8" to (0x1907 to 0x1401), "R8" to (0x1903 to 0x1401), "RG8" to (0x8227 to 0x1401), "L8" to (0x1909 to 0x1401), "LA8" to (0x190A to 0x1401), "A8" to (0x1906 to 0x1401),
                "RGB565" to (0x1907 to 0x8363), "RGBA4444" to (0x1908 to 0x8033), "RGB5A1" to (0x1908 to 0x8034))[f.name]
            val base = raw?.first ?: when (f.name) { "BC4", "EAC_R11" -> 0x1903; "BC5", "EAC_RG11" -> 0x8227; else -> if (f.alpha) 0x1908 else 0x1907 }
            val h = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN); h.put(K1); h.putInt(0x04030201)
            h.putInt(raw?.second ?: 0).putInt(if (raw?.second == 0x1401 || raw == null) 1 else 2).putInt(raw?.first ?: 0).putInt(f.gl).putInt(base).putInt(p.w).putInt(p.h).putInt(0).putInt(0).putInt(1).putInt(list.size).putInt(0)
            return ktx1(h.array(), list)
        }
        private fun ktx1(head: ByteArray, levels: List<ByteArray>): ByteArray { val o = ByteArrayOutputStream(); o.write(head)
            for (b in levels) { o.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(b.size).array()); o.write(b); while (o.size() % 4 != 0) o.write(0) }; return o.toByteArray() }
    }
}

/** PNG 读写。不用系统的 Bitmap：它会把半透明的颜色乘上透明度，来回一次颜色就变了。 */
internal object Png {
    val MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 13, 10, 26, 10)
    class Info(val w: Int, val h: Int, val bits: Int, val color: Int, val laced: Boolean, val alpha: Boolean) {
        val name get() = when (color) { 0 -> "灰度"; 2 -> "RGB"; 3 -> "调色板"; 4 -> "灰度+透明"; else -> "RGBA" } + " $bits 位"
    }
    private fun chunks(b: ByteArray, each: (String, Int, Int) -> Boolean) { val r = ByteBuffer.wrap(b); var p = 8
        while (p + 8 <= b.size) { val n = r.getInt(p); if (n < 0) throw Broken("PNG 不完整"); if (!each(String(b, p + 4, 4, Charsets.ISO_8859_1), p + 8, n)) return; if (n > b.size - p - 12) return; p += 12 + n } }

    fun info(b: ByteArray): Info {
        if (b.size < 33) throw Broken("PNG 不完整"); val r = ByteBuffer.wrap(b); val w = r.getInt(16); val h = r.getInt(20); val bits = b[24].toInt(); val c = b[25].toInt()
        if (w !in 1..65536 || h !in 1..65536 || c !in setOf(0, 2, 3, 4, 6) || bits !in setOf(1, 2, 4, 8, 16)) throw Broken("PNG 文件头不对")
        var t = false; chunks(b) { k, _, _ -> if (k == "tRNS") t = true; k != "IDAT" && k != "IEND" }
        return Info(w, h, bits, c, b[28].toInt() != 0, c == 4 || c == 6 || t)
    }

    fun read(b: ByteArray): Pixels {
        val i = info(b); if (i.w.toLong() * i.h > Tex.MAX_PIXELS) throw Unsupported("图过大（${i.w}×${i.h}）"); if (i.laced) throw Unsupported("这是隔行存放的 PNG，先用 image.edit 另存一份再转")
        var pal = ByteArray(0); var tr: ByteArray? = null; val z = ByteArrayOutputStream()
        chunks(b) { k, p, n -> if (n > b.size - p) throw Broken("PNG 不完整"); when (k) { "PLTE" -> pal = b.copyOfRange(p, p + n); "tRNS" -> tr = b.copyOfRange(p, p + n); "IDAT" -> z.write(b, p, n) }; k != "IEND" }
        val ch = when (i.color) { 0, 3 -> 1; 2 -> 3; 4 -> 2; else -> 4 }; val row = (i.w * ch * i.bits + 7) / 8; val bpp = maxOf(1, ch * i.bits / 8)
        val inf = Inflater(); val o = ByteArray(i.w * i.h * 4); var prev = ByteArray(row); var cur = ByteArray(row); val f = ByteArray(1); val t = tr
        try { inf.setInput(z.toByteArray()); fun fill(a: ByteArray) { var n = 0; while (n < a.size) { val k = inf.inflate(a, n, a.size - n); if (k == 0 && (inf.finished() || inf.needsInput() || inf.needsDictionary())) throw Broken("PNG 的像素不完整"); n += k } }
            for (y in 0 until i.h) { fill(f); fill(cur)
                for (x in 0 until row) { val a = if (x >= bpp) cur[x - bpp].toInt() and 255 else 0; val u = prev[x].toInt() and 255; val c = if (x >= bpp) prev[x - bpp].toInt() and 255 else 0
                    cur[x] = (cur[x] + when (f[0].toInt()) { 0 -> 0; 1 -> a; 2 -> u; 3 -> (a + u) / 2; 4 -> { val p = a + u - c; val pa = Math.abs(p - a); val pu = Math.abs(p - u); val pc = Math.abs(p - c); if (pa <= pu && pa <= pc) a else if (pu <= pc) u else c }; else -> throw Broken("PNG 的像素不对") }).toByte() }
                for (x in 0 until i.w) {
                    fun raw(k: Int): Int = when (i.bits) { 16 -> { val q = (x * ch + k) * 2; ((cur[q].toInt() and 255) shl 8) or (cur[q + 1].toInt() and 255) }; 8 -> cur[x * ch + k].toInt() and 255; else -> (cur[x * i.bits / 8].toInt() and 255 ushr (8 - i.bits - x * i.bits % 8)) and ((1 shl i.bits) - 1) }
                    fun s(k: Int): Int = raw(k).let { if (i.bits == 16) (it * 255 + 32767) / 65535 else if (i.bits == 8) it else it * 255 / ((1 shl i.bits) - 1) }
                    fun key(k: Int) = ((t!![k * 2].toInt() and 255) shl 8) or (t[k * 2 + 1].toInt() and 255)
                    val d = (y * i.w + x) * 4; fun put(r: Int, g: Int, bl: Int, a: Int) { o[d] = r.toByte(); o[d + 1] = g.toByte(); o[d + 2] = bl.toByte(); o[d + 3] = a.toByte() }
                    when (i.color) {
                        0 -> { val v = s(0); put(v, v, v, if (t != null && t.size >= 2 && raw(0) == key(0)) 0 else 255) }
                        2 -> put(s(0), s(1), s(2), if (t != null && t.size >= 6 && raw(0) == key(0) && raw(1) == key(1) && raw(2) == key(2)) 0 else 255)
                        3 -> { val v = raw(0); if (v * 3 + 2 >= pal.size) throw Broken("PNG 的调色板不完整"); put(pal[v * 3].toInt(), pal[v * 3 + 1].toInt(), pal[v * 3 + 2].toInt(), if (t != null && v < t.size) t[v].toInt() else 255) }
                        4 -> { val v = s(0); put(v, v, v, s(1)) }
                        else -> put(s(0), s(1), s(2), s(3))
                    }
                }
                val x = prev; prev = cur; cur = x }
        } finally { inf.end() }
        return Pixels(i.w, i.h, o)
    }

    fun write(p: Pixels): ByteArray {
        val ch = if (p.transparent) 4 else 3; val row = p.w * ch; val o = ByteArrayOutputStream(); o.write(MAGIC)
        fun chunk(k: String, d: ByteArray, n: Int = d.size) { val t = k.toByteArray(Charsets.ISO_8859_1); val c = CRC32().apply { update(t); update(d, 0, n) }
            o.write(ByteBuffer.allocate(4).putInt(n).array()); o.write(t); o.write(d, 0, n); o.write(ByteBuffer.allocate(4).putInt(c.value.toInt()).array()) }
        chunk("IHDR", ByteBuffer.allocate(13).putInt(p.w).putInt(p.h).put(8).put(if (ch == 4) 6 else 2).put(0).put(0).put(0).array())
        val z = Deflater(6); val buf = ByteArray(1 shl 16); val line = ByteArray(row + 1); val old = ByteArray(row); val cur = ByteArray(row)
        fun drain() { while (true) { val n = z.deflate(buf); if (n > 0) chunk("IDAT", buf, n) else return } }
        try { for (y in 0 until p.h) { for (x in 0 until p.w) for (c in 0 until ch) cur[x * ch + c] = p.rgba[(y * p.w + x) * 4 + c]
                // 每行减去上一行，压得更小
                line[0] = 2; for (x in 0 until row) line[x + 1] = (cur[x] - old[x]).toByte(); System.arraycopy(cur, 0, old, 0, row)
                z.setInput(line.copyOf()); drain() }
            z.finish(); drain() } finally { z.end() }
        chunk("IEND", ByteArray(0)); return o.toByteArray()
    }
}
