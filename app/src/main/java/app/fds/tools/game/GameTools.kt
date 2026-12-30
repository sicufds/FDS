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
    val IDS = setOf("archive.inspect", "archive.extract", "archive.rebuild", "texture.info", "texture.convert") + PackScan.IDS
    /** 是不是工作区里的路径。权限判断和真正打开文件必须用同一条规则。 */
    fun inWorkspace(path: String) = (path.startsWith("files/") || path.startsWith("repos/")) && path.split('/', '\\').none { it == ".." }

    fun s(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    fun n(a: JsonObject, k: String, d: Int) = (a[k] as? JsonPrimitive)?.intOrNull ?: d
    fun yes(a: JsonObject, k: String) = s(a, k) == "true"
    fun bad(m: String): Nothing = throw ToolException(ErrorCodes.INVALID_ARGUMENTS, m)

    fun source(c: Context, path: String): File {
        val f = if (inWorkspace(path)) CodeWorkspace.resolve(c, path) else FsGuard.resolveRead(c, path)
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这个文件：$path。工作区中的写 files/…，手机中的写 Download/…")
        return f
    }
    fun small(f: File): ByteArray { if (f.length() > Npk.MAX_ENTRY) bad("文件超过 ${Npk.MAX_ENTRY / 1048576} MB"); return f.readBytes() }
    fun workspace(c: Context, path: String, what: String): File { if (!inWorkspace(path)) bad("$what 要写工作区中的路径，以 files/ 开头"); return CodeWorkspace.resolve(c, path) }
    /** 新文件：已经有的不覆盖。 */
    fun fresh(f: File, path: String): File { if (f.exists()) bad("$path 已存在，请更换名称"); f.parentFile?.mkdirs(); return f }
    fun room(c: Context, more: Long) { if (!app.fds.Workspaces.currentIsExternal(c) && DataFiles.total(c) + more > DataFiles.MAX_TOTAL) throw ToolException(ErrorCodes.EXECUTION_FAILED, "工作区空间不足（上限 1GB），请先清理，或分批处理") }
    fun save(f: File, b: ByteArray) { val t = File(f.parentFile, "." + f.name + ".part"); try { t.writeBytes(b); check(t.renameTo(f)) { "写不进去" } } finally { t.delete() } }
    fun folder(name: String) = name.replace(Regex("[^\\w\\u4e00-\\u9fff.-]"), "_").trim('.').ifEmpty { "pack" }.take(60)
    fun stopped() { if (Thread.currentThread().isInterrupted) throw ToolException(ErrorCodes.EXECUTION_FAILED, "已停止") }

    /** 认得出但处理不了的，返回 supported=false 和原因，不当成出错：智能体要能接着看别的资源。 */
    fun answer(block: () -> JsonObject): JsonObject = try { block() }
        catch (e: Unsupported) { buildJsonObject { put("supported", false); put("reason", e.message) } }
        catch (e: Broken) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "文件不完整或不合规：" + e.message) }
        catch (e: java.io.EOFException) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "文件不完整") }
        catch (e: InterruptedException) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "已停止") }
        catch (e: OutOfMemoryError) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "内存不够，这个资源过大") }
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
    override val descriptor = with(Game) { tool("archive.inspect", "看游戏资源包", "看 NXPK / .npk 游戏资源包里有什么：每个资源的编号、文件名、格式、尺寸、压缩方式、原始大小、能不能读。只读。" +
        "path 写工作区路径 files/…，或手机路径 Download/…；资源包在 zip、apk 文件里时，inner 写它在里面的位置。format 只看一种格式（如 ktx），query 按文件名找，offset/limit 翻页（一次最多 200 条）。" +
        "entry 写文件名，或 id:编号，直接看那一个的内容。hex 按字节分页，limit 默认 1024、最大 2048，把 next_offset 传给 offset 接着读，末页无 next_offset。已安装的应用写 安装包:包名/assets/…。加密的内容只标出来，不解密。",
        RiskLevel.LOW, true, listOf("path")) { str("path"); str("inner"); str("entry"); str("format", 20); str("query", 100); int("offset"); int("limit") } }
    override fun describeAction(arguments: JsonObject) = "看资源包 " + Game.s(arguments, "path")
    override fun execute(arguments: JsonObject): JsonObject = Game.answer { Pack.open(context, Game.source(context, Game.s(arguments, "path")), Game.s(arguments, "inner")).use { Pack.inspect(it, arguments) } }
}

class ArchiveExtractTool(private val context: Context) : Tool {
    override val descriptor = with(Game) { tool("archive.extract", "导出包中的文件", "把 NXPK / .npk 资源包，或 zip、7z、tar、gz、bz2、xz 压缩包中的文件原样取到工作区，内容一个字节不变。" +
        "资源包用 ids 指定编号（来自 archive.inspect）、format 取一种格式、query 按文件名取，一次最多 500 个，多的用 offset 接着来；资源包在 zip、apk 文件里时，inner 写它在里面的位置。普通压缩包用 query（全部取出写 *）或 format。" +
        "png=true 时，能解码的贴图旁边再放一张 PNG。out 是工作区文件夹，不写就放 files/unpacked/ 或 files/unz/ 下。取不出来的会逐个写明原因。",
        RiskLevel.LOW, false, listOf("path")) { str("path"); str("inner"); ids("ids"); str("format", 20); str("query", 100); int("offset"); bool("png"); str("out") } }
    override fun describeAction(arguments: JsonObject) = "把 " + Game.s(arguments, "path") + " 中的" + (Game.s(arguments, "format").ifEmpty { null }?.let { " $it " } ?: "") + "文件取到工作区，不改原包"
    override fun execute(arguments: JsonObject): JsonObject = Game.answer {
        val src = Game.source(context, Game.s(arguments, "path")); val inner = Game.s(arguments, "inner"); val kind = if (inner.isEmpty()) app.fds.tools.files.Packs.kind(app.fds.tools.files.Src(src).use { it.part(0, 512) }) else null
        if (kind != null) Pack.unpack(context, src, kind, arguments) else Pack.open(context, src, inner).use { Pack.extract(context, it, arguments, inner.substringAfterLast('/').ifEmpty { src.name }.substringBeforeLast('.')) }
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
        if (TextureCodec.ready && !old) TextureCodec.check(b)?.let { throw Broken("编出来的文件未通过 libktx 检查：$it") }
        val back = Tex.parse(b); val near = psnr(p, back.pixels()); Game.room(context, b.size.toLong()); Game.save(out, b)
        buildJsonObject { put("supported", true); put("path", name); put("bytes", b.size); with(Game) { texture(back) }; put("checked", if (TextureCodec.ready && !old) "libktx 读取通过" else "已读回核对")
            put("similarity", near); if (p.transparent && back.hasAlpha == false) put("note", "该格式不支持透明通道，图中的透明信息已丢失") }
    }

    private fun psnr(a: Pixels, b: Pixels): String { var e = 0.0; val n = a.w * a.h
        for (i in 0 until n * 4) if (i % 4 != 3) { val d = (a.rgba[i].toInt() and 255) - (b.rgba[i].toInt() and 255); e += d * d }
        return if (e == 0.0) "颜色和原图完全一样" else String.format(java.util.Locale.US, "颜色 PSNR %.1f dB（35 以上肉眼难分辨；只有一两个通道的格式会偏低）", 10 * Math.log10(255.0 * 255.0 * n * 3 / e)) }
}

class ArchiveRebuildTool(private val context: Context) : Tool {
    override val descriptor = with(Game) { tool("archive.rebuild", "重新打包资源包", "照着原来的 NXPK / .npk 资源包另写一个新包，替换其中几个资源；原包只读，不会改。replace 写 [{\"id\":12,\"file\":\"files/a.ktx\"}]，一次最多 200 个。" +
        "out 写新包的位置：files/…，或手机路径（不能已存在）。没换的资源逐字节核对，换了的解压出来核对。贴图和原来的格式、尺寸、级数不一样时会提醒。加密的资源换不了。" +
        "无法识别校验算法时会停下，确定要继续加 keep_checksums=true。",
        RiskLevel.MEDIUM, false, listOf("path", "replace", "out")) { str("path"); str("out"); bool("keep_checksums")
            put("replace", buildJsonObject { put("type", "array"); put("maxItems", 200); put("items", buildJsonObject { put("type", "object"); put("properties", buildJsonObject { int("id"); str("file") }); put("required", buildJsonArray { add(JsonPrimitive("id")); add(JsonPrimitive("file")) }) }) }) } }
    private fun list(a: JsonObject) = (a["replace"] as? JsonArray)?.map { val o = it as? JsonObject ?: Game.bad("replace 的每一项要写成 {id, file}"); Game.n(o, "id", -1) to Game.s(o, "file") }.orEmpty()
    override fun describeAction(arguments: JsonObject) = try { val l = list(arguments); "照 " + Game.s(arguments, "path") + " 另做一个新包 " + Game.s(arguments, "out") + "，替换 ${l.size} 个资源，原包不动：\n" + l.take(20).joinToString("\n") { "· 第 ${it.first} 个 ← ${it.second}" } } catch (_: ToolException) { "重新打包资源包" }
    override fun execute(arguments: JsonObject): JsonObject = Game.answer {
        val a = arguments; val l = list(a); if (l.isEmpty()) Game.bad("replace 是空的"); if (l.size > 200) Game.bad("一次最多换 200 个"); if (l.map { it.first }.toSet().size != l.size) Game.bad("同一个编号写了两次")
        val src = Game.source(context, Game.s(a, "path")); val name = Game.s(a, "out"); val inside = Game.inWorkspace(name); if (name.isBlank()) Game.bad("写 out（新包放哪）")
        val changes = l.associate { (id, f) -> id to Game.small(Game.workspace(context, f, "file").also { if (!it.isFile) Game.bad("没有这个文件：$f") }) }
        val more = src.length() + changes.values.sumOf { it.size.toLong() }; if (changes.values.sumOf { it.size.toLong() } > Npk.MAX_ENTRY) Game.bad("一次换的内容加起来不能超过 ${Npk.MAX_ENTRY / 1048576} MB，分几次做")
        val out = if (inside) { Game.room(context, more); CodeWorkspace.resolve(context, name) } else FsGuard.resolve(context, name).also { FsGuard.requireNotRoot(it) }
        if (out.canonicalFile == src.canonicalFile) Game.bad("out 不能是原包")
        Game.fresh(out, name); if (out.parentFile?.isDirectory != true) Game.bad("无法新建文件夹：$name"); if (out.parentFile!!.usableSpace < more + 50_000_000) Game.bad("空间不足，要 ${more / 1048576 + 50} MB")
        Npk.open(src).use { p ->
            val notes = ArrayList<String>()
            for ((id, d) in changes) { val e = p.entries.getOrNull(id) ?: Game.bad("包里没有第 $id 个资源（共 ${p.count} 个，从 0 开始）"); if (e.problem != null) continue
                val was = Tex.sniff(p.head(e)); val now = Tex.sniff(d); if (was.first != now.first) notes.add("第 $id 个原来是 ${was.first}，换成了 ${now.first}") else if (was.second != now.second) notes.add("第 $id 个原来是 ${was.second}，换成了 ${now.second}") }
            val r = p.rebuild(out, changes, Game.yes(a, "keep_checksums")) { Thread.currentThread().isInterrupted }
            buildJsonObject { put("supported", true); put("path", name); put("bytes", r.bytes); put("replaced", changes.size); put("moved_to_end", r.moved); put("verified", true); put("checked_entries", r.checked); put("original", "未改动")
                put("checksum", if (r.storedSum == null || r.rawSum == null) "无法识别算法，旧校验值原样留着，游戏可能不认" else "已重新计算：" + r.storedSum.label + "；" + r.rawSum.label)
                if (notes.isNotEmpty()) put("warnings", JsonArray(notes.take(50).map { JsonPrimitive(it) })) }
        }
    }
}
