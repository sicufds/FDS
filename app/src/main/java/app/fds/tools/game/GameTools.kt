package app.fds.tools.game

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.device.CodeWorkspace
import app.fds.tools.files.DataFiles
import app.fds.tools.files.FsGuard
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.File

/** 游戏资源工具共用的部分：路径、参数、报错。权限按 [app.fds.core.cage.ToolEffects] 归类，和别的文件工具走同一套判断。 */
internal object Game {
    val IDS = setOf("archive.inspect", "archive.extract", "archive.rebuild", "texture.info", "texture.convert")
    /** 是不是工作区里的路径。权限判断和真正打开文件必须用同一条规则。 */
    fun inWorkspace(path: String) = (path.startsWith("files/") || path.startsWith("repos/")) && path.split('/', '\\').none { it == ".." }

    fun s(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    fun n(a: JsonObject, k: String, d: Int) = (a[k] as? JsonPrimitive)?.intOrNull ?: d
    fun yes(a: JsonObject, k: String) = s(a, k) == "true"
    fun bad(m: String): Nothing = throw ToolException(ErrorCodes.INVALID_ARGUMENTS, m)

    fun source(c: Context, path: String): File {
        val f = if (inWorkspace(path)) CodeWorkspace.resolve(c, path) else FsGuard.resolveRead(c, path)
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这个文件：$path。工作区里的写 files/…，手机里的写 Download/…")
        return f
    }
    fun small(f: File): ByteArray { if (f.length() > Npk.MAX_ENTRY) bad("文件超过 ${Npk.MAX_ENTRY / 1048576} MB"); return f.readBytes() }
    fun workspace(c: Context, path: String, what: String): File { if (!inWorkspace(path)) bad("$what 要写工作区里的路径，以 files/ 开头"); return CodeWorkspace.resolve(c, path) }
    /** 新文件：已经有的不覆盖。 */
    fun fresh(f: File, path: String): File { if (f.exists()) bad("$path 已经有了，换个名字"); f.parentFile?.mkdirs(); return f }
    fun room(c: Context, more: Long) { if (!app.fds.Workspaces.currentIsExternal(c) && DataFiles.total(c) + more > DataFiles.MAX_TOTAL) throw ToolException(ErrorCodes.EXECUTION_FAILED, "工作区放不下了（上限 1GB），先清理，或者分几批做") }
    fun save(f: File, b: ByteArray) { val t = File(f.parentFile, "." + f.name + ".part"); try { t.writeBytes(b); check(t.renameTo(f)) { "写不进去" } } finally { t.delete() } }
    fun folder(name: String) = name.replace(Regex("[^\\w\\u4e00-\\u9fff.-]"), "_").trim('.').ifEmpty { "pack" }.take(60)
    fun stopped() { if (Thread.currentThread().isInterrupted) throw ToolException(ErrorCodes.EXECUTION_FAILED, "已停止") }

    /** 认得出但处理不了的，返回 supported=false 和原因，不当成出错：智能体要能接着看别的资源。 */
    fun answer(block: () -> JsonObject): JsonObject = try { block() }
        catch (e: Unsupported) { buildJsonObject { put("supported", false); put("reason", e.message) } }
        catch (e: Broken) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "文件不完整或不合规：" + e.message) }
        catch (e: java.io.EOFException) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "文件不完整") }
        catch (e: InterruptedException) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "已停止") }
        catch (e: OutOfMemoryError) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "内存不够，这个资源太大") }
        catch (e: IllegalStateException) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "处理失败：" + (e.message ?: "")) }

    fun JsonObjectBuilder.texture(t: Tex) {
        put("container", t.container); put("width", t.w); put("height", t.h); put("pixel_format", t.formatName); put("compression", t.compression)
        if (t.fmt != null && t.fmt.kind != Fmt.Kind.RAW) { put("block", "${t.fmt.bw}x${t.fmt.bh}"); put("bits_per_pixel", Math.round(t.fmt.bytes * 800.0 / (t.fmt.bw * t.fmt.bh)) / 100.0) }
        put("alpha", when (t.hasAlpha) { true -> "有透明通道"; false -> "没有"; null -> "不确定" })
        put("srgb", t.fmt?.srgb == true); put("mipmaps", t.levels); if (t.mipGen) put("mipmaps_note", "文件要求载入时自动生成缩小图")
        if (t.levels > 1) put("mipmap_sizes", (0 until t.levels).joinToString(" ") { "${t.wide(it)}x${t.high(it)}" })
        if (t.depth > 1) put("depth", t.depth); if (t.layers > 1) put("layers", t.layers); if (t.faces > 1) put("faces", t.faces)
        if (t.container == "KTX2") put("supercompression", when (t.scheme) { 0 -> "没有"; 1 -> "BasisLZ"; 2 -> "Zstandard"; 3 -> "ZLIB"; else -> "未知（${t.scheme}）" })
        if (t.meta.isNotEmpty()) put("metadata", buildJsonObject { t.meta.forEach { (k, v) -> put(k, v) } })
        put("to_png", t.noDecode ?: "可以"); put("re_encode", t.noEncode ?: "可以")
    }

    fun tool(id: String, name: String, about: String, risk: RiskLevel, reads: Boolean, required: List<String>, props: JsonObjectBuilder.() -> Unit) = ToolDescriptor(
        id = id, version = 1, name = name, description = about,
        inputSchema = buildJsonObject { put("type", "object"); put("properties", buildJsonObject(props)); put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } }); put("additionalProperties", false) },
        risk = risk, requiredCapabilities = emptySet(), approval = ApprovalMode.NEVER, timeoutMs = 300_000, readOnly = reads)
    fun JsonObjectBuilder.str(k: String, max: Int = 300) = put(k, buildJsonObject { put("type", "string"); put("maxLength", max) })
    fun JsonObjectBuilder.int(k: String) = put(k, buildJsonObject { put("type", "integer") })
    fun JsonObjectBuilder.bool(k: String) = put(k, buildJsonObject { put("type", "boolean") })
    fun JsonObjectBuilder.ids(k: String) = put(k, buildJsonObject { put("type", "array"); put("maxItems", 500); put("items", buildJsonObject { put("type", "integer") }) })
    fun ids(a: JsonObject) = (a["ids"] as? JsonArray)?.map { (it as? JsonPrimitive)?.intOrNull ?: bad("ids 要写成数字，如 [3, 15]") }.orEmpty()
}

class ArchiveInspectTool(private val context: Context) : Tool {
    override val descriptor = with(Game) { tool("archive.inspect", "看游戏资源包", "看 NXPK / .npk 游戏资源包里有什么：每个资源的编号、格式、尺寸、压缩方式、原始大小、能不能读。只读。" +
        "path 写工作区路径 files/…，或手机路径 Download/…。format 只看一种格式（如 ktx），query 按文件名找，offset/limit 翻页（一次最多 200 条）。加密的内容只标出来，不解密。",
        RiskLevel.LOW, true, listOf("path")) { str("path"); str("format", 20); str("query", 100); int("offset"); int("limit") } }
    override fun describeAction(arguments: JsonObject) = "看资源包 " + Game.s(arguments, "path")
    override fun execute(arguments: JsonObject): JsonObject = Game.answer {
        val a = arguments; val only = Game.s(a, "format").lowercase().trimStart('.'); val q = Game.s(a, "query").lowercase(); val from = Game.n(a, "offset", 0).coerceAtLeast(0); val max = Game.n(a, "limit", 50).coerceIn(1, 200)
        Npk.open(Game.source(context, Game.s(a, "path"))).use { p ->
            val kinds = HashMap<String, Int>(); val zips = HashMap<String, Int>(); val bad = HashMap<String, Int>(); val rows = ArrayList<JsonObject>(); var hit = 0; var raw = 0L
            fun HashMap<String, Int>.more(k: String) = merge(k, 1, Int::plus)
            for (e in p.entries) {
                if (e.id % 256 == 0) Game.stopped()
                val (kind, note) = if (e.problem != null) "?" to "" else Tex.sniff(p.head(e)); raw += e.size
                kinds.more(if (e.size == 0L) "空" else kind); zips.more(e.zipName); e.problem?.let { bad.more(it) }
                if (only.isNotEmpty() && kind != only || q.isNotEmpty() && !e.key.lowercase().contains(q)) continue
                if (hit++ in from until from + max) rows.add(buildJsonObject {
                    put("id", e.id); put("name", e.key); put("format", kind); if (note.isNotEmpty()) put("detail", note); put("compression", e.zipName); put("stored", e.stored); put("size", e.size)
                    put("supported", e.problem == null); e.problem?.let { put("reason", it) } })
            }
            fun top(m: Map<String, Int>) = buildJsonObject { m.entries.sortedByDescending { it.value }.take(30).forEach { put(it.key, it.value) } }
            buildJsonObject {
                put("supported", true); put("type", "NXPK"); put("count", p.count); put("file_bytes", p.file.length()); put("raw_bytes", raw); put("has_names", p.entries.firstOrNull()?.name != null); put("mode_fields", p.fields.joinToString(","))
                put("formats", top(kinds)); put("compressions", top(zips)); if (bad.isNotEmpty()) put("unsupported", top(bad))
                val (z, r) = p.sums(); put("checksum", "存储：${z?.label ?: "认不出"}；原始：${r?.label ?: "认不出"}")
                put("matched", hit); put("entries", JsonArray(rows)); if (hit > from + rows.size) put("next_offset", from + rows.size)
            }
        }
    }
}

class ArchiveExtractTool(private val context: Context) : Tool {
    override val descriptor = with(Game) { tool("archive.extract", "导出游戏资源", "把 NXPK / .npk 资源包里的资源原样导出到工作区（KTX、PNG、DDS 等二进制内容一个字节不变）。用 ids 指定编号（来自 archive.inspect），或用 format 导出一种格式，一次最多 500 个，多的用 offset 接着导。" +
        "png=true 时，能解码的贴图旁边再放一张 PNG。out 是工作区文件夹，不写就放 files/unpacked/包名/。导不出来的会逐个写明原因。",
        RiskLevel.LOW, false, listOf("path")) { str("path"); ids("ids"); str("format", 20); int("offset"); bool("png"); str("out") } }
    override fun describeAction(arguments: JsonObject) = "把 " + Game.s(arguments, "path") + " 里的" + (Game.s(arguments, "format").ifEmpty { null }?.let { " $it " } ?: "") + "资源导出到工作区，不改原包"
    override fun execute(arguments: JsonObject): JsonObject = Game.answer {
        val a = arguments; val ids = Game.ids(a); val only = Game.s(a, "format").lowercase().trimStart('.'); if (ids.isEmpty() && only.isEmpty()) Game.bad("写 ids（要导出的编号）或 format（如 ktx）")
        val src = Game.source(context, Game.s(a, "path")); val to = Game.s(a, "out").trimEnd('/').ifEmpty { "files/unpacked/" + Game.folder(src.nameWithoutExtension) }; val dir = Game.workspace(context, to, "out")
        if (dir.isFile) Game.bad("out 要写文件夹")
        Npk.open(src).use { p ->
            val all = if (ids.isNotEmpty()) ids.distinct().map { p.entries.getOrNull(it) ?: Game.bad("包里没有第 $it 个资源（共 ${p.count} 个，从 0 开始）") }
                else p.entries.filter { if (it.id % 256 == 0) Game.stopped(); it.problem == null && Tex.sniff(p.head(it)).first == only }
            val from = Game.n(a, "offset", 0).coerceAtLeast(0); val pick = all.drop(from).take(500); Game.room(context, pick.sumOf { it.size }); dir.mkdirs()
            val done = ArrayList<JsonObject>(); val failed = ArrayList<JsonObject>(); val png = Game.yes(a, "png")
            for (e in pick) { Game.stopped()
                try {
                    val d = p.data(e); val kind = Tex.sniff(d).first.let { if (it == "?") "bin" else it }
                    // 包里的文件名只取最后一段，前面加编号：不会写到别的文件夹，也不会重名
                    val base = "%06d_".format(java.util.Locale.US, e.id) + Game.folder(e.key.substringAfterLast('/')); val name = if (base.endsWith(".$kind", true)) base else "$base.$kind"
                    val f = File(dir, name); Game.save(f, d); var shown = ""
                    if (png && kind in setOf("ktx", "dds")) shown = try { val g = File(dir, name.substringBeforeLast('.') + ".png"); Game.save(g, Png.write(Tex.parse(d).pixels())); CodeWorkspace.rel(context, g) } catch (x: Unsupported) { "转不了：" + x.message } catch (x: Broken) { "转不了：" + x.message }
                    done.add(buildJsonObject { put("id", e.id); put("path", CodeWorkspace.rel(context, f)); put("bytes", d.size); if (shown.isNotEmpty()) put("png", shown) })
                } catch (x: Unsupported) { failed.add(buildJsonObject { put("id", e.id); put("reason", x.message) }) } catch (x: Broken) { failed.add(buildJsonObject { put("id", e.id); put("reason", x.message) }) }
            }
            buildJsonObject { put("dir", to); put("extracted", done.size); put("files", JsonArray(done.take(100))); if (done.size > 100) put("note", "只列了前 100 个，其余也在 dir 里，文件名开头就是编号")
                if (failed.isNotEmpty()) put("failed", JsonArray(failed.take(100))); if (all.size > from + pick.size) put("next_offset", from + pick.size) }
        }
    }
}

class TextureInfoTool(private val context: Context) : Tool {
    override val descriptor = with(Game) { tool("texture.info", "看贴图信息", "看 KTX、KTX2、DDS、PNG 贴图的尺寸、像素格式、压缩方式、透明通道、缩小图（mipmaps）级数、附加信息，以及能不能转成 PNG、能不能照原参数重新编码。只读。path 写 files/… 或手机路径。",
        RiskLevel.LOW, true, listOf("path")) { str("path") } }
    override fun describeAction(arguments: JsonObject) = "看贴图信息 " + Game.s(arguments, "path")
    override fun execute(arguments: JsonObject): JsonObject = Game.answer {
        val f = Game.source(context, Game.s(arguments, "path")); val t = Tex.parse(Game.small(f))
        buildJsonObject { put("supported", true); put("bytes", f.length()); with(Game) { texture(t) } }
    }
}

class TextureConvertTool(private val context: Context) : Tool {
    override val descriptor = with(Game) { tool("texture.convert", "转换贴图", "KTX、KTX2、DDS → PNG，PNG → KTX、KTX2。" +
        "转成 PNG：out 写 files/x.png；level、layer、face 选第几级、层、面，默认 0。" +
        "转成 KTX：最好用 like 给出原来的贴图（files/…），像素格式、缩小图级数、附加信息都照它的来，尺寸要一样；没有原贴图时用 format 写格式（如 ASTC_6x6、ETC2_RGBA8、ETC2_RGB8、BC7、RGBA8，要 sRGB 就在后面加 _sRGB），mipmaps=true 生成全部缩小图；out 写 .ktx 或 .ktx2。" +
        "quality：fast、medium（默认）、best。大图用 best 会很慢。结果在工作区，原文件不动。",
        RiskLevel.LOW, false, listOf("path", "out")) { str("path"); str("out"); str("like"); str("format", 40); bool("mipmaps"); str("quality", 10); int("level"); int("layer"); int("face") } }
    override fun describeAction(arguments: JsonObject) = "把贴图 " + Game.s(arguments, "path") + " 转成 " + Game.s(arguments, "out")
    override fun execute(arguments: JsonObject): JsonObject = Game.answer {
        val a = arguments; val name = Game.s(a, "out"); val kind = name.substringAfterLast('.', "").lowercase(); if (kind !in setOf("png", "ktx", "ktx2")) Game.bad("out 的结尾要是 .png、.ktx 或 .ktx2")
        val quality = when (Game.s(a, "quality").lowercase()) { "", "medium" -> 1; "fast" -> 0; "best" -> 2; else -> Game.bad("quality 只能是 fast、medium、best") }
        val out = Game.fresh(Game.workspace(context, name, "out"), name); val t = Tex.parse(Game.small(Game.source(context, Game.s(a, "path")))); val p = t.pixels(Game.n(a, "level", 0), Game.n(a, "layer", 0), Game.n(a, "face", 0)); Game.stopped()
        if (kind == "png") { val b = Png.write(p); Game.room(context, b.size.toLong()); Game.save(out, b)
            return@answer buildJsonObject { put("supported", true); put("path", name); put("width", p.w); put("height", p.h); put("bytes", b.size); put("transparent", p.transparent)
                t.meta["KTXorientation"]?.let { put("orientation", it); if ("T=u" in it || it.drop(1).startsWith("u")) put("note", "这张贴图是从下往上存的，PNG 看起来会上下颠倒。改的时候保持这个方向，转回去才对") } } }
        val like = Game.s(a, "like"); val b: ByteArray
        if (like.isNotEmpty()) {
            val old = Tex.parse(Game.small(Game.workspace(context, like, "like").also { if (!it.isFile) Game.bad("没有这个文件：$like") }))
            if ((old.container == "KTX2") != (kind == "ktx2") && old.container == "KTX2") Game.bad("原贴图是 KTX2，out 的结尾要写 .ktx2")
            if (old.container == "KTX1" && kind == "ktx2") Game.bad("原贴图是 KTX1，out 的结尾要写 .ktx")
            b = Tex.like(old, p, quality)
        } else {
            val f = Fmt.named(Game.s(a, "format").ifEmpty { Game.bad("写 like（照哪张原贴图）或 format（像素格式）") }) ?: Game.bad("没有「${Game.s(a, "format")}」这种格式。可以用：" + Fmt.ALL.filter { it.encodes && !it.srgb }.joinToString("、") { it.name })
            b = Tex.fresh(f, p, if (Game.yes(a, "mipmaps")) Tex.fullChain(p.w, p.h) else 1, kind == "ktx2", quality)
        }
        Game.stopped()
        // 存之前先读回来一遍：读不通的不留下
        val old = Tex.parse(b).fmt?.name in setOf("L8", "LA8", "A8")   // 旧式灰度格式 libktx 不认，只靠下面自己读回来核对
        if (TextureCodec.ready && !old) TextureCodec.check(b)?.let { throw Broken("编出来的文件没有通过 libktx 检查：$it") }
        val back = Tex.parse(b); val near = psnr(p, back.pixels()); Game.room(context, b.size.toLong()); Game.save(out, b)
        buildJsonObject { put("supported", true); put("path", name); put("bytes", b.size); with(Game) { texture(back) }; put("checked", if (TextureCodec.ready && !old) "libktx 读取通过" else "已读回核对")
            put("similarity", near); if (p.transparent && back.hasAlpha == false) put("note", "这种格式没有透明通道，图里的透明没有了") }
    }

    private fun psnr(a: Pixels, b: Pixels): String { var e = 0.0; val n = a.w * a.h
        for (i in 0 until n * 4) if (i % 4 != 3) { val d = (a.rgba[i].toInt() and 255) - (b.rgba[i].toInt() and 255); e += d * d }
        return if (e == 0.0) "颜色和原图完全一样" else String.format(java.util.Locale.US, "颜色 PSNR %.1f dB（35 以上肉眼难分辨；只有一两个通道的格式会偏低）", 10 * Math.log10(255.0 * 255.0 * n * 3 / e)) }
}

class ArchiveRebuildTool(private val context: Context) : Tool {
    override val descriptor = with(Game) { tool("archive.rebuild", "重新打包资源包", "照着原来的 NXPK / .npk 资源包另写一个新包，换掉其中几个资源；原包只读，不会改。replace 写 [{\"id\":12,\"file\":\"files/a.ktx\"}]，一次最多 200 个。" +
        "out 写新包的位置：files/…，或手机路径（不能已经存在）。没换的资源逐字节核对，换了的解压出来核对。贴图和原来的格式、尺寸、级数不一样时会提醒。加密的资源换不了。" +
        "认不出校验算法时会停下，确定要继续加 keep_checksums=true。",
        RiskLevel.MEDIUM, false, listOf("path", "replace", "out")) { str("path"); str("out"); bool("keep_checksums")
            put("replace", buildJsonObject { put("type", "array"); put("maxItems", 200); put("items", buildJsonObject { put("type", "object"); put("properties", buildJsonObject { int("id"); str("file") }); put("required", buildJsonArray { add(JsonPrimitive("id")); add(JsonPrimitive("file")) }) }) }) } }
    private fun list(a: JsonObject) = (a["replace"] as? JsonArray)?.map { val o = it as? JsonObject ?: Game.bad("replace 的每一项要写成 {id, file}"); Game.n(o, "id", -1) to Game.s(o, "file") }.orEmpty()
    override fun describeAction(arguments: JsonObject) = try { val l = list(arguments); "照 " + Game.s(arguments, "path") + " 另做一个新包 " + Game.s(arguments, "out") + "，换掉 ${l.size} 个资源，原包不动：\n" + l.take(20).joinToString("\n") { "· 第 ${it.first} 个 ← ${it.second}" } } catch (_: ToolException) { "重新打包资源包" }
    override fun execute(arguments: JsonObject): JsonObject = Game.answer {
        val a = arguments; val l = list(a); if (l.isEmpty()) Game.bad("replace 是空的"); if (l.size > 200) Game.bad("一次最多换 200 个"); if (l.map { it.first }.toSet().size != l.size) Game.bad("同一个编号写了两次")
        val src = Game.source(context, Game.s(a, "path")); val name = Game.s(a, "out"); val inside = Game.inWorkspace(name); if (name.isBlank()) Game.bad("写 out（新包放哪）")
        val changes = l.associate { (id, f) -> id to Game.small(Game.workspace(context, f, "file").also { if (!it.isFile) Game.bad("没有这个文件：$f") }) }
        val more = src.length() + changes.values.sumOf { it.size.toLong() }; if (changes.values.sumOf { it.size.toLong() } > Npk.MAX_ENTRY) Game.bad("一次换的内容加起来不能超过 ${Npk.MAX_ENTRY / 1048576} MB，分几次做")
        val out = if (inside) { Game.room(context, more); CodeWorkspace.resolve(context, name) } else FsGuard.resolve(context, name).also { FsGuard.requireNotRoot(it) }
        if (out.canonicalFile == src.canonicalFile) Game.bad("out 不能是原包")
        Game.fresh(out, name); if (out.parentFile?.isDirectory != true) Game.bad("建不了文件夹：$name"); if (out.parentFile!!.usableSpace < more + 50_000_000) Game.bad("空间不够，要 ${more / 1048576 + 50} MB")
        Npk.open(src).use { p ->
            val notes = ArrayList<String>()
            for ((id, d) in changes) { val e = p.entries.getOrNull(id) ?: Game.bad("包里没有第 $id 个资源（共 ${p.count} 个，从 0 开始）"); if (e.problem != null) continue
                val was = Tex.sniff(p.head(e)); val now = Tex.sniff(d); if (was.first != now.first) notes.add("第 $id 个原来是 ${was.first}，换成了 ${now.first}") else if (was.second != now.second) notes.add("第 $id 个原来是 ${was.second}，换成了 ${now.second}") }
            val r = p.rebuild(out, changes, Game.yes(a, "keep_checksums")) { Thread.currentThread().isInterrupted }
            buildJsonObject { put("supported", true); put("path", name); put("bytes", r.bytes); put("replaced", changes.size); put("moved_to_end", r.moved); put("verified", true); put("checked_entries", r.checked); put("original", "没有改动")
                put("checksum", if (r.storedSum == null || r.rawSum == null) "认不出算法，旧校验值原样留着，游戏可能不认" else "已重新计算：" + r.storedSum.label + "；" + r.rawSum.label)
                if (notes.isNotEmpty()) put("warnings", JsonArray(notes.take(50).map { JsonPrimitive(it) })) }
        }
    }
}
