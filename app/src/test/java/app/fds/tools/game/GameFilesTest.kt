package app.fds.tools.game

import app.fds.core.cage.Cls
import app.fds.core.cage.ToolEffects
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.random.Random

class GameFilesTest {
    private fun crc(b: ByteArray) = CRC32().apply { update(b) }.value.toInt()
    private fun tmp() = File.createTempFile("npk", ".npk").also { it.deleteOnExit() }
    private class Item(val data: ByteArray, val zip: Int, val lock: Int = 0)
    private val text = "resource ".repeat(500).toByteArray()
    private fun noise(n: Int) = Random(n).nextBytes(n)

    /** 照格式说明手写一个包，不经过被测代码的写入部分。 */
    private fun pack(items: List<Item>, width: Int = 28, names: Boolean = false, first: Boolean = false, sum: (ByteArray) -> Int = ::crc): File {
        val zs = items.map { Npk.pack(it.zip, it.data) }; val head = if (first) 24 + items.size * width else 24
        val at = ArrayList<Int>(); var p = (head + 15) / 16 * 16; for (z in zs) { at.add(p); p = (p + z.size + 15) / 16 * 16 }
        val index = if (first) 24 else p; val tail = if (names) ByteArray(16) + items.indices.joinToString("") { "ui\\icon_$it.ktx\u0000" }.toByteArray() else ByteArray(0)
        val b = ByteBuffer.allocate(if (first) p else p + items.size * width + tail.size).order(ByteOrder.LITTLE_ENDIAN)
        b.put("NXPK".toByteArray()).putInt(items.size).putInt(0).putInt(if (names) 256 else 0).putInt(0).putInt(index)
        zs.forEachIndexed { i, z -> b.position(at[i]); b.put(z) }
        b.position(index); items.forEachIndexed { i, it -> if (width == 32) b.putLong(0x1234567890L + i) else b.putInt(1000 + i)
            b.putInt(at[i]).putInt(zs[i].size).putInt(it.data.size).putInt(sum(zs[i])).putInt(sum(it.data)).putShort(it.zip.toShort()).putShort(it.lock.toShort()) }
        if (!first) b.put(tail)
        return tmp().also { it.writeBytes(b.array()) }
    }
    private val some = listOf(Item(text, 0), Item(text, 1), Item(noise(5000), 2), Item(text, 2), Item(noise(300), 1, 3))

    private fun pageArgs(offset: Int, limit: Int? = null) = kotlinx.serialization.json.buildJsonObject {
        put("entry", kotlinx.serialization.json.JsonPrimitive("id:0"))
        put("offset", kotlinx.serialization.json.JsonPrimitive(offset))
        if (limit != null) put("limit", kotlinx.serialization.json.JsonPrimitive(limit))
    }

    private fun checkHex(page: kotlinx.serialization.json.JsonObject, data: ByteArray, offset: Int, count: Int) {
        assertEquals(offset.toString(), page["offset"].toString())
        assertEquals(count.toString(), page["count"].toString())
        assertEquals((offset + count).takeIf { it < data.size }?.toString(), page["next_offset"]?.toString())
        val hex = (page["hex"] as kotlinx.serialization.json.JsonPrimitive).content
        val out = java.io.ByteArrayOutputStream()
        if (hex.isNotEmpty()) for (line in hex.lines()) {
            assertEquals(offset + out.size(), line.substringBefore(" ").toInt(16))
            for (byte in line.substring(10, 58).trim().split(" ")) out.write(byte.toInt(16))
        }
        assertArrayEquals(data.copyOfRange(offset, offset + count), out.toByteArray())
    }

    @Test fun hexPagesReturnEveryByteOfOneCompressedEntry() {
        val data = ByteArray(8197) { it.toByte() }
        Npk.open(pack(listOf(Item(data, 1)))).use { p ->
            var offset = 0
            while (true) {
                val page = Pack.inspect(p, pageArgs(offset))
                checkHex(page, data, offset, minOf(1024, data.size - offset))
                offset = page["next_offset"]?.toString()?.toInt() ?: break
            }
            assertEquals(8192, offset)
            checkHex(Pack.inspect(p, pageArgs(13, 257)), data, 13, 257)
            checkHex(Pack.inspect(p, pageArgs(2, 50000)), data, 2, 2048)
            checkHex(Pack.inspect(p, pageArgs(5, 1)), data, 5, 1)
            checkHex(Pack.inspect(p, pageArgs(data.size + 10)), data, data.size, 0)
        }
    }

    @Test fun hexLastPageAndTextUseTheirOwnUnits() {
        for (size in listOf(0, 1, 255, 256, 257, 1024, 1025, 2048)) {
            val data = ByteArray(size) { it.toByte() }
            val start = (size - 1024).coerceAtLeast(0)
            val page = kotlinx.serialization.json.buildJsonObject { with(Pack) { streamContent(data.inputStream(), size.toLong(), pageArgs(start)) } }
            checkHex(page, data, start, size - start)
        }
        Npk.open(pack(listOf(Item("字".repeat(6100).toByteArray(), 0)))).use { p ->
            val page = Pack.inspect(p, pageArgs(1, 2))
            assertEquals("6001", page["next_offset"].toString())
            assertEquals("6100", page["total_chars"].toString())
            assertFalse("hex" in page)
        }
    }

    @Test fun hexCrossesPreviewBoundaryEvenWithoutGzipSize() {
        val data = ByteArray(3_002_050) { it.toByte() }
        val gz = tmp()
        java.util.zip.GZIPOutputStream(gz.outputStream()).use { it.write(data) }
        for (start in listOf(2_999_995, 3_001_019, 3_002_043)) {
            val page = app.fds.tools.files.Packs.withEntry(gz, "gz", gz.nameWithoutExtension) { item, input ->
                kotlinx.serialization.json.buildJsonObject { with(Pack) { streamContent(input, item.size, pageArgs(start)) } }
            }!!
            checkHex(page, data, start, minOf(1024, data.size - start))
        }
    }

    @Test fun readsBothLayouts() {
        for (w in listOf(28, 32)) for (first in listOf(false, true)) Npk.open(pack(some, w, first = first)).use { p ->
            assertEquals(w, p.width); assertEquals(5, p.count)
            for (i in 0..3) assertArrayEquals("$w $i", some[i].data, p.data(p.entries[i]))
            assertArrayEquals(text.copyOf(160), p.head(p.entries[3])); assertArrayEquals(text.copyOf(160), p.head(p.entries[1]))
            assertTrue(p.entries[4].problem!!.contains("加密")); assertEquals(0, p.head(p.entries[4]).size)
            try { p.data(p.entries[4]); fail() } catch (_: Unsupported) { }
        }
        Npk.open(pack(some, names = true)).use { assertEquals("ui/icon_2.ktx", it.entries[2].name) }
        assertNull(Npk.open(pack(some)).use { it.entries[0].name })
    }

    /** 安装包里没压缩的资源包：不解出来，直接在里面读；换个位置结果也一样。 */
    @Test fun readsAPackInsideAnApk() {
        val pack = pack(some, names = true); val raw = pack.readBytes(); val apk = tmp()
        java.util.zip.ZipOutputStream(apk.outputStream()).use { z -> z.setComment("说明"); fun put(n: String, b: ByteArray, stored: Boolean) { val e = java.util.zip.ZipEntry(n); if (stored) { e.method = java.util.zip.ZipEntry.STORED; e.size = b.size.toLong(); e.crc = crc(b).toLong() and 0xFFFFFFFFL }; z.putNextEntry(e); z.write(b); z.closeEntry() }
            put("classes.dex", noise(3000), false); put("assets/res.npk", raw, true); put("assets/small.npk", raw, false); put("assets/res.npk.txt", text, true) }
        val at = app.fds.tools.files.ZipSlice.find(apk, "assets/res.npk")!!; assertTrue(at.stored); assertEquals(raw.size.toLong(), at.size); assertFalse(app.fds.tools.files.ZipSlice.find(apk, "assets/small.npk")!!.stored); assertNull(app.fds.tools.files.ZipSlice.find(apk, "assets/none"))
        Npk.open(apk, at.offset, at.size).use { p -> assertEquals(raw.size.toLong(), p.length); for (i in 0..3) assertArrayEquals(some[i].data, p.data(p.entries[i]))
            fun s(k: String, a: Map<String, String>) = Pack.inspect(p, kotlinx.serialization.json.JsonObject(a.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }))[k].toString()
            assertEquals("5", s("matched", emptyMap())); assertEquals("1", s("matched", mapOf("query" to "icon_3"))); assertEquals("5", s("matched", mapOf("format" to "ktx")))
            // 看一个的内容：编号、文件名都行；文字给原文并能接着读，别的给字节
            for (one in listOf("1", "ui/icon_1.ktx", "icon_1.ktx", "UI\\icon_1.ktx")) assertTrue(one, "resource resource" in s("text", mapOf("entry" to one))); assertEquals("4500", s("total_chars", mapOf("entry" to "1"))); assertTrue("00000000" in s("hex", mapOf("entry" to "2")))
            assertThrows(Broken::class.java) { s("text", mapOf("entry" to "没有")) }; assertThrows(Unsupported::class.java) { s("text", mapOf("entry" to "4")) } }
        assertThrows(Broken::class.java) { Npk.open(apk, at.offset, apk.length()) }; assertThrows(Broken::class.java) { app.fds.tools.files.ZipSlice.find(tmp().also { it.writeBytes(noise(500)) }, "a") }
    }

    @Test fun assetsOfAnAppAreJudgedByTheApp() {
        assertEquals(setOf(Cls.C1, Cls.D1), ToolEffects.of("device.apk_asset") { "" }!!.classes); assertTrue("device.apk_asset" in app.fds.relay.Remember.ONCE)
        for (ok in listOf("assets/a.npk", "res/raw/x", "assets/a/b c.ktx")) assertTrue(ok, app.fds.tools.device.ApkAssetTool.open(ok)); for (no in listOf("classes.dex", "assets/../classes.dex", "assets/", "/assets/a", "assets//a", "AndroidManifest.xml", "res/layout/a.xml", "")) assertFalse(no, app.fds.tools.device.ApkAssetTool.open(no))
    }

    @Test fun saysWhatItIsWhenItCannotRead() {
        fun why(b: ByteArray): String = try { Npk.open(tmp().also { it.writeBytes(b) }).close(); "" } catch (e: Unsupported) { e.message!! } catch (e: Broken) { e.message!! }
        assertTrue("EXPK" in why("EXPK".toByteArray() + ByteArray(60))); assertTrue("NeoplePack" in why("NeoplePack_Bill\u0000".toByteArray() + ByteArray(60)))
        assertTrue("file.inspect" in why("PK\u0003\u0004".toByteArray() + ByteArray(60))); assertTrue("无法识别" in why(noise(64))); assertTrue("过短" in why("NXPK".toByteArray()))
        val good = pack(some).readBytes(); assertTrue("未下载完整" in why(good.copyOf(good.size / 2)))
        // 目录被加密：数字全部对不上
        val at = ByteBuffer.wrap(good).order(ByteOrder.LITTLE_ENDIAN).getInt(20); assertTrue("可能已加密" in why(good.copyOf().also { for (i in at until it.size) it[i] = (it[i].toInt() xor 0x5A).toByte() }))
    }

    @Test fun rebuildChangesOnlyWhatWasAsked() {
        for (w in listOf(28, 32)) for (first in listOf(false, true)) for (sum in listOf<(ByteArray) -> Int>(::crc, Npk::murmur, { 0 })) {
            val src = pack(some, w, names = !first, first = first, sum = sum); val was = src.readBytes(); val out = tmp().also { it.delete() }
            val bigger = noise(9000); val smaller = "ok".toByteArray()
            Npk.open(src).use { p -> val r = p.rebuild(out, mapOf(1 to bigger, 3 to smaller), false); assertEquals(1, r.moved); assertEquals(5, r.checked) }
            assertArrayEquals("原包", was, src.readBytes())
            Npk.open(out).use { n ->
                assertArrayEquals(bigger, n.data(n.entries[1])); assertArrayEquals(smaller, n.data(n.entries[3])); assertArrayEquals(some[0].data, n.data(n.entries[0])); assertArrayEquals(some[2].data, n.data(n.entries[2]))
                assertEquals(sum(bigger), n.entries[1].rawSum); assertEquals(sum(n.stored(n.entries[1])), n.entries[1].storedSum); assertEquals(3, n.entries[4].lock)
                if (!first) assertEquals("ui/icon_1.ktx", n.entries[1].name); assertEquals(0L, n.entries[1].offset % 16)
            }
            // 再换一次也一样
            val twice = tmp().also { it.delete() }; Npk.open(out).use { it.rebuild(twice, mapOf(0 to bigger), false) }; Npk.open(twice).use { assertArrayEquals(bigger, it.data(it.entries[0])); assertArrayEquals(smaller, it.data(it.entries[3])) }
        }
    }

    @Test fun rebuildStopsWhenUnsure() {
        val out = tmp().also { it.delete() }
        Npk.open(pack(some)).use { p -> try { p.rebuild(out, mapOf(4 to text), false); fail() } catch (e: Unsupported) { assertTrue("加密" in e.message!!) }; try { p.rebuild(out, mapOf(9 to text), false); fail() } catch (_: Broken) { } }
        // 校验值对不上任何一种算法
        val odd = pack(some, sum = { it.size * 7 + 1 }); Npk.open(odd).use { p -> try { p.rebuild(out, mapOf(0 to noise(50)), false); fail() } catch (e: Unsupported) { assertTrue("keep_checksums" in e.message!!) }
            assertFalse(out.exists()); assertEquals(null, p.rebuild(out, mapOf(0 to noise(50)), true).rawSum) }
        assertEquals(0, out.parentFile!!.listFiles { f -> f.name == "." + out.name + ".part" }!!.size)
    }

    /** 两个编号指向同一段数据：换一个不能连带改掉另一个。 */
    @Test fun sharedDataIsNotOverwritten() {
        val src = pack(listOf(Item(text, 0), Item(text, 0), Item(noise(40), 1))); val b = src.readBytes(); val r = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN); val at = r.getInt(20)
        r.putInt(at + 28 + 4, r.getInt(at + 4)); src.writeBytes(b); val out = tmp().also { it.delete() }
        Npk.open(src).use { assertEquals(1, it.rebuild(out, mapOf(0 to "x".toByteArray()), false).moved) }
        Npk.open(out).use { assertEquals("x", String(it.data(it.entries[0]))); assertArrayEquals(text, it.data(it.entries[1])) }
    }

    @Test fun lz4RoundTripAndRefusesGarbage() {
        for (d in listOf(ByteArray(0), byteArrayOf(1), text, noise(70_000), ByteArray(300_000), text + noise(20) + text)) assertArrayEquals(d, Lz4.unpack(Lz4.pack(d), d.size))
        for (i in 0 until 3000) try { Lz4.unpack(noise(i % 90 + 1).also { it[0] = i.toByte() }, 200) } catch (_: Broken) { }
        // Murmur3 的公开测试值
        assertEquals(0x248bfa47, Npk.murmur("hello".toByteArray())); assertEquals(0, Npk.murmur(ByteArray(0)))
    }

    // ---- 贴图 ----
    private fun picture(w: Int, h: Int, alpha: Boolean = true) = Pixels(w, h, ByteArray(w * h * 4) { val x = it / 4 % w; val y = it / 4 / w; when (it % 4) { 0 -> x * 255 / w; 1 -> y * 255 / h; 2 -> (x + y) * 255 / (w + h); else -> if (alpha) 255 - x * 200 / w else 255 }.toByte() })
    private fun worst(a: Pixels, b: Pixels, ch: Int = 4) = (0 until a.rgba.size).filter { it % 4 < ch }.maxOf { Math.abs((a.rgba[it].toInt() and 255) - (b.rgba[it].toInt() and 255)) }

    @Test fun pngKeepsEveryPixel() {
        for (alpha in listOf(true, false)) { val p = picture(37, 21, alpha); val b = Png.write(p); assertArrayEquals(p.rgba, Png.read(b).rgba); val t = Tex.parse(b); assertEquals("PNG 37 21 $alpha", "${t.container} ${t.w} ${t.h} ${t.hasAlpha}") }
        // 全透明的地方颜色也要留着：游戏贴图常在那里存别的数据
        val hidden = Pixels(1, 1, byteArrayOf(10, 20, 30, 0)); assertArrayEquals(hidden.rgba, Png.read(Png.write(hidden)).rgba)
        assertThrows(Broken::class.java) { Png.read(Png.write(picture(37, 21)).copyOf(200)) }
    }

    @Test fun plainFormatsNeedNoCodec() {
        for (n in listOf("RGBA8", "BGRA8", "RGB8", "RGB565", "RGBA4444", "RGB5A1", "L8", "LA8")) { val f = Fmt.named(n)!!; val p = picture(13, 7, false); val b = Tex.fresh(f, p, 4, false, 1); val t = Tex.parse(b)
            assertEquals(n, "$n 13 7 4 KTX1", "${t.formatName} ${t.w} ${t.h} ${t.levels} ${t.container}"); assertEquals(3, t.wide(2))
            if (n[0] != 'L') assertTrue(n + worst(p, t.pixels()), worst(p, t.pixels()) <= when (n) { "RGB565", "RGB5A1" -> 5; "RGBA4444" -> 9; else -> 0 })
            assertEquals("1 1", t.pixels(3).let { "${it.w} ${it.h}" })
            assertArrayEquals("照原样重新编码", b, Tex.like(t, t.pixels(), 1).let { if (n == "L8" || n == "LA8") it.copyOf(68) + b.drop(68) else it }.let { x -> x.copyOf(64 + 4 + f.row1(13) * 7) + b.drop(64 + 4 + f.row1(13) * 7) }) }
        for (cut in listOf(10, 63, 70)) assertThrows(Exception::class.java) { Tex.parse(Tex.fresh(Fmt.named("RGBA8")!!, picture(8, 8), 1, false, 1).copyOf(cut)) }
        assertEquals("ASTC_6x6 sRGB", Fmt.named("astc 6x6 srgb")!!.label); assertNull(Fmt.named("srgb")); assertEquals("ETC2_RGBA8", Fmt.gl(0x9278, 0, 0)!!.name); assertEquals("RGBA8", Fmt.gl(0x1908, 0x1908, 0x1401)!!.name)
    }

    @Test fun mipmapsDoNotBleedHiddenColour() {
        val p = Pixels(2, 1, byteArrayOf(-1, 0, 0, -1, 0, -1, 0, 0)).half(); assertEquals("-1 0 0", p.rgba.take(3).joinToString(" "))
        assertEquals(1, Tex.fullChain(1, 1)); assertEquals(12, Tex.fullChain(2048, 1024))
    }

    @Test fun differentSizeIsRefused() {
        val t = Tex.parse(Tex.fresh(Fmt.named("RGBA8")!!, picture(8, 8), 1, false, 1)); val e = assertThrows(Unsupported::class.java) { Tex.like(t, picture(8, 4), 1) }; assertTrue("8×8" in e.message!!)
    }

    /** 要有编好的 libktx：先跑 experiments/ktx-codec/build.sh host，再加 -Dfds.ktx=位置。没有就跳过。 */
    @Test fun compressedFormats() {
        assumeTrue(TextureCodec.ready)
        for (f in Fmt.ALL.filter { it.encodes && it.kind != Fmt.Kind.RAW }) for (two in listOf(false, true)) {
            if (two && f.name == "ETC1_RGB8") continue
            val name = "${f.label} $two"; val p = picture(50, 34, f.alpha && f.name != "BC1_RGBA"); val b = Tex.fresh(f, p, Tex.fullChain(50, 34), two, 1); assertNull(name, TextureCodec.check(b))
            val t = Tex.parse(b); assertEquals(name, "${if (f.name == "ETC2_RGB8" && false) "" else f.label} 50 34 6", "${t.formatName} ${t.w} ${t.h} ${t.levels}")
            val ch = when (f.name) { "EAC_R11", "BC4" -> 1; "EAC_RG11", "BC5" -> 2; else -> 4 }; val limit = if (f.bw * f.bh >= 80) 40 else 24
            assertTrue(name + worst(p, t.pixels(), ch), worst(p, t.pixels(), ch) <= limit)
            // 照原贴图重新编码：除了像素，别的字节都不变
            val again = Tex.like(t, p, 1); assertNull(name, TextureCodec.check(again)); assertEquals(name, b.size, again.size); assertArrayEquals(name, b.copyOf(64), again.copyOf(64)); assertArrayEquals(name, b, again)
        }
        assertThrows(Unsupported::class.java) { Tex.fresh(Fmt.named("BC1_RGBA")!!, picture(8, 8), 1, false, 1) }
        val z = TextureCodec.zstd(text); assertArrayEquals(text, TextureCodec.unzstd(z, text.size + 1)); assertArrayEquals(text.copyOf(20), TextureCodec.unzstd(z, 20))
        Npk.open(pack(listOf(Item(text, 3), Item(noise(500), 3), Item(text, 1)))).use { p -> assertArrayEquals(text, p.data(p.entries[0])); val o = tmp().also { it.delete() }; p.rebuild(o, mapOf(0 to noise(8000)), false); Npk.open(o).use { assertArrayEquals(noise(8000), it.data(it.entries[0])) } }
        assertThrows(IllegalStateException::class.java) { TextureCodec.unzstd(noise(80), 100) }; assertNotNull(TextureCodec.check(noise(200)))
    }

    // ---- 权限 ----
    @Test fun phoneFilesAreCountedAsPhoneFiles() {
        fun of(id: String, vararg a: Pair<String, String>) = ToolEffects.of(id) { k -> a.toMap()[k].orEmpty() }!!.classes
        assertEquals(setOf(Cls.D1), of("archive.diff", "before" to "snap1"))
        for (id in Game.IDS - "archive.diff") { assertEquals(id, setOf(Cls.D1), of(id, "path" to "files/a.npk", "out" to "files/b")); assertEquals(id, setOf(Cls.D1), of(id, "path" to "repos/r/a.npk"))
            for (p in listOf("Download/a.npk", "/sdcard/files/a", " files/a", "files/../../a", "files\\..\\a/b", "")) assertTrue("$id $p", Cls.D2 in of(id, "path" to p)); assertTrue(id, Cls.D2 in of(id, "path" to "files/a.npk", "out" to "Download/b.npk")) }
    }
}
