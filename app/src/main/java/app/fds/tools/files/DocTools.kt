package app.fds.tools.files

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import java.io.File
import java.util.zip.ZipFile
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

private fun docStr(max: Int): JsonObject = buildJsonObject { put("type", "string"); put("maxLength", max) }
private fun docInt(): JsonObject = buildJsonObject { put("type", "integer") }
private fun docArg(a: JsonObject, k: String): String? = (a[k] as? JsonPrimitive)?.contentOrNull
private fun docNum(a: JsonObject, k: String): Int? = (a[k] as? JsonPrimitive)?.intOrNull

/**
 * doc.read：读 Word(.docx) / Excel(.xlsx) / PowerPoint(.pptx) / 文本类文件。
 * 省 token 的用法：长文件先用 query 搜关键词只拿相关片段，或者用 offset 分段读，别一次读完。
 */
class DocReadTool(private val context: Context) : Tool {
    private val OFFICE = setOf("docx", "pptx", "xlsx", "pdf", "doc", "xls", "ppt")
    override val descriptor = ToolDescriptor(
        id = "doc.read", version = 1, name = "读文档",
        description = "读文档文字：docx、xlsx（一行一行，格子用制表符隔开）、pptx（按页）、txt/md/csv/json/html 等。" +
            "path：文件路径；query：只返回包含这个词的片段（长文件先用它）；offset：从第几个字开始（默认 0）；limit：最多读多少字（默认 3000，最大 8000）；" +
            "sheet：xlsx 的第几张表（默认 1）。返回中的 next_offset 表示还有后续。PDF 逐页识别文字，一次 6 页，sheet 是起始页。内容会发给云端 AI。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("path", docStr(300)); put("query", docStr(100))
                put("offset", docInt()); put("limit", docInt()); put("sheet", docInt())
            })
            put("required", JsonArray(listOf(JsonPrimitive("path"))))
            put("additionalProperties", false)
        },
        // 1.9.62：读文档和读代码一样是只读，不再每次弹窗（能力优先；写、删、往外发仍然要确认）
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 40_000,
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject) =
        "读取文档：" + (docArg(arguments, "path") ?: "") + (docArg(arguments, "query")?.let { "（搜：$it）" } ?: "")

    private fun zipText(z: ZipFile, name: String): String? {
        val e = z.getEntry(name) ?: return null
        if (e.size > 30_000_000) throw ToolException(ErrorCodes.EXECUTION_FAILED, "文档内部文件过大，不读")
        return z.getInputStream(e).use { it.readBytes() }.toString(Charsets.UTF_8)
    }

    private fun names(z: ZipFile): Set<String> = z.entries().asSequence().map { it.name }.toSet()

    override fun execute(arguments: JsonObject): JsonObject {
        val f = FsGuard.resolveRead(context, docArg(arguments, "path"))
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "文件不存在")
        val ext = f.extension.lowercase()
        // 不是文档也不是文字：按内容认格式，给出能看的部分，不直接说读不了
        if (ext !in OFFICE) { val head = Src(f).use { it.part(0, 4096) }; if (f.length() > 60_000_000 || head.any { it.toInt() == 0 } || Packs.kind(head) != null) return FileInspectTool(context).look(f, buildJsonObject { docArg(arguments, "query")?.let { put("query", it) }; docNum(arguments, "offset")?.let { put("offset", it) } }) }
        if (f.length() > 60_000_000) throw ToolException(ErrorCodes.EXECUTION_FAILED, "文件过大（超过 60MB），不读")
        var kind = ext
        var extra: String? = null
        val text: String = when (ext) {
            "docx" -> ZipFile(f).use { z ->
                DocText.docxText(zipText(z, "word/document.xml") ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "不是有效的 docx"))
            }
            "pptx" -> ZipFile(f).use { z ->
                val slides = DocText.slides(names(z)) { zipText(z, it) }
                if (slides.isEmpty()) throw ToolException(ErrorCodes.EXECUTION_FAILED, "不是有效的 pptx")
                slides.mapIndexed { i, n -> "【第 ${i + 1} 页】\n" + DocText.pptxSlideText(zipText(z, n) ?: "") }.joinToString("\n\n")
            }
            "xlsx" -> ZipFile(f).use { z ->
                val shared = zipText(z, "xl/sharedStrings.xml")?.let { DocText.sharedStrings(it) } ?: emptyList()
                val sheets = DocText.sheets(names(z)) { zipText(z, it) }
                if (sheets.isEmpty()) throw ToolException(ErrorCodes.EXECUTION_FAILED, "不是有效的 xlsx")
                val k = ((docNum(arguments, "sheet") ?: 1) - 1).coerceIn(0, sheets.size - 1)
                extra = "第 ${k + 1}/${sheets.size} 张表" + "「" + sheets[k].first + "」；所有表：" + sheets.joinToString("、") { it.first }
                DocText.sheetText(zipText(z, sheets[k].second) ?: "", shared)
            }
            // 在手机上逐页识别文字，扫描件也能读；一次 6 页，sheet 是起始页
            "pdf" -> {
                val from = (docNum(arguments, "sheet") ?: 1).coerceAtLeast(1)
                val (t, total) = try { app.fds.ProjectFileOps.pdfText(f, from - 1, 6) }
                    catch (_: Exception) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "PDF 无法打开（可能有密码或已损坏）") }
                if (from > total) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "这份 PDF 只有 $total 页")
                val to = minOf(total, from + 5)
                extra = "第 $from 到 $to 页，共 $total 页" + (if (to < total) "；接着读用 sheet=${to + 1}" else "") + "。文字由识别得到，可能有个别错字"
                t
            }
            "doc", "xls", "ppt" -> throw ToolException(ErrorCodes.EXECUTION_FAILED, "旧版 Office 格式无法读取，请另存为 docx/xlsx/pptx")
            else -> {
                kind = "text"
                val bytes = f.inputStream().use { it.readNBytes0(3_000_000) }
                DocText.decode(bytes)
            }
        }
        val query = docArg(arguments, "query")?.trim().orEmpty()
        return buildJsonObject {
            put("kind", kind)
            put("total_chars", text.length)
            extra?.let { put("info", it) }
            if (query.isNotEmpty()) {
                val hits = DocText.snippets(text, query)
                put("matches", hits.size)
                put("snippets", JsonArray(hits.map { (pos, s) -> JsonPrimitive("@$pos: $s") }))
                if (hits.isEmpty()) put("note", "未找到「$query」")
            } else {
                val off = (docNum(arguments, "offset") ?: 0).coerceIn(0, text.length)
                val lim = (docNum(arguments, "limit") ?: 3000).coerceIn(200, 8000)
                val end = minOf(text.length, off + lim)
                put("offset", off)
                put("text", text.substring(off, end))
                if (end < text.length) put("next_offset", end)
            }
        }
    }

    private fun java.io.InputStream.readNBytes0(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() < max) { val n = read(buf); if (n < 0) break; out.write(buf, 0, n) }
        return out.toByteArray()
    }
}

/**
 * image.edit：缩小、压缩、转格式、旋转、裁剪一张图片，存成新文件（不改原图）。
 * 做素材、发给别的 AI 应用前先缩小，能少传很多数据。
 */
class ImageEditTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "image.edit", version = 1, name = "处理图片",
        description = "处理一张图片并存成新文件（不改原图）。path：原图；max_side：长边最大像素（缩小用）；quality：1-100（jpg/webp 压缩质量，默认 85）；" +
            "format：jpg、png、webp（默认跟原图）；rotate：90、180、270；crop：裁剪区域，用百分比写 x,y,宽,高，例如 0,0,50,100 表示左半边；" +
            "out：新文件路径（可选，默认在原图旁边加 _edit）。返回新文件路径、尺寸和大小。每次都会先问用户。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("path", docStr(300)); put("out", docStr(300)); put("format", docStr(10)); put("crop", docStr(40))
                put("max_side", docInt()); put("quality", docInt()); put("rotate", docInt())
            })
            put("required", JsonArray(listOf(JsonPrimitive("path"))))
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM,
        requiredCapabilities = setOf(Capability.LAUNCH_APPS),
        approval = ApprovalMode.ALWAYS,
        timeoutMs = 40_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject) = "处理图片：" + (docArg(arguments, "path") ?: "") + (try { shrunk(FsGuard.resolveRead(context, docArg(arguments, "path"))) } catch (_: Exception) { "" })
    /** 原图太大、只能先缩小再处理时要说明，旋转和换格式也一样。 */
    private fun shrunk(f: File): String { val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(f.absolutePath, o); val k = shrink(o.outWidth, o.outHeight)
        return if (k == 1) "" else "（原图 ${o.outWidth}×${o.outHeight} 过大，将先缩小到约 ${o.outWidth / k}×${o.outHeight / k}）" }
    private fun shrink(w: Int, h: Int): Int { var k = 1; while (maxOf(w, h) / k > 4096) k *= 2; return k }

    override fun execute(arguments: JsonObject): JsonObject {
        val src = FsGuard.resolveRead(context, docArg(arguments, "path"))
        if (!src.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "图片不存在")
        if (src.length() > 80_000_000) throw ToolException(ErrorCodes.EXECUTION_FAILED, "图片过大，不处理")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(src.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw ToolException(ErrorCodes.EXECUTION_FAILED, "这不是能读的图片")
        // 解码时就缩小，避免大图占满内存
        val sample = shrink(bounds.outWidth, bounds.outHeight)
        var bmp: Bitmap = app.fds.Upright.decode(src.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "图片解码失败")

        docArg(arguments, "crop")?.trim()?.takeIf { it.isNotEmpty() }?.let { c ->
            val p = c.split(",", "，").mapNotNull { it.trim().toFloatOrNull() }
            if (p.size != 4 || p.any { it < 0f || it > 100f } || p[2] <= 0f || p[3] <= 0f) {
                throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "crop 要写成 x,y,宽,高（百分比，如 0,0,50,100）")
            }
            val x = (bmp.width * p[0] / 100f).toInt().coerceIn(0, bmp.width - 1)
            val y = (bmp.height * p[1] / 100f).toInt().coerceIn(0, bmp.height - 1)
            val w = (bmp.width * p[2] / 100f).toInt().coerceIn(1, bmp.width - x)
            val h = (bmp.height * p[3] / 100f).toInt().coerceIn(1, bmp.height - y)
            bmp = Bitmap.createBitmap(bmp, x, y, w, h)
        }
        val rot = docNum(arguments, "rotate") ?: 0
        if (rot != 0) {
            if (rot !in listOf(90, 180, 270)) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "rotate 只能是 90、180、270")
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot.toFloat()) }, true)
        }
        docNum(arguments, "max_side")?.let { m ->
            if (m < 16) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "max_side 过小")
            val big = maxOf(bmp.width, bmp.height)
            if (big > m) {
                val k = m.toFloat() / big
                bmp = Bitmap.createScaledBitmap(bmp, maxOf(1, (bmp.width * k).toInt()), maxOf(1, (bmp.height * k).toInt()), true)
            }
        }

        val fmt = (docArg(arguments, "format")?.trim()?.lowercase()?.trimStart('.')?.ifEmpty { null }
            ?: docArg(arguments, "out")?.trim()?.substringAfterLast('.', "")?.lowercase()?.takeIf { it in setOf("jpg", "jpeg", "png", "webp") }   // out 写了 .png 就存成 png
            ?: src.extension.lowercase())
            .let { if (it == "jpeg") "jpg" else it }
        val (compress, ext) = when (fmt) {
            "png" -> Bitmap.CompressFormat.PNG to "png"
            "webp" -> Bitmap.CompressFormat.WEBP to "webp"
            else -> Bitmap.CompressFormat.JPEG to "jpg"
        }
        val q = (docNum(arguments, "quality") ?: 85).coerceIn(1, 100)

        val outArg = docArg(arguments, "out")?.trim().orEmpty()
        val dest: File = if (outArg.isNotEmpty()) {
            FsGuard.resolve(context, outArg).also { FsGuard.requireNotRoot(it) }
        } else {
            var n = 0
            var cand: File
            do {
                cand = File(src.parentFile, src.nameWithoutExtension + "_edit" + (if (n == 0) "" else "_$n") + "." + ext)
                n++
            } while (cand.exists() && n < 100)
            cand
        }
        if (dest.canonicalPath == src.canonicalPath) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "不会覆盖原图，换一个 out 名字")
        dest.parentFile?.mkdirs()
        // JPEG 不支持透明：先垫白底
        val toSave = if (ext == "jpg" && bmp.hasAlpha()) {
            val flat = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
            val cv = android.graphics.Canvas(flat)
            cv.drawColor(android.graphics.Color.WHITE)
            cv.drawBitmap(bmp, 0f, 0f, null)
            flat
        } else bmp
        if (dest.exists()) moveToRecycle(context, dest, true)   // out 指到已有的文件：旧的先留一份在回收站
        dest.outputStream().use { toSave.compress(compress, q, it) }
        // 原图来自另一台手机时，新图也要登记；登记不了就不留
        try { app.fds.core.cage.RemotePictures.follow(context, src, dest) } catch (e: Exception) { dest.delete(); throw ToolException(ErrorCodes.EXECUTION_FAILED, "这张图来自另一台手机，新图未能登记来源，未保存。") }
        val root = FsGuard.root().canonicalPath
        return buildJsonObject {
            put("path", dest.canonicalPath.removePrefix(root).trimStart('/'))
            put("width", toSave.width)
            put("height", toSave.height)
            put("bytes", dest.length())
            put("from_bytes", src.length())
        }
    }
}
