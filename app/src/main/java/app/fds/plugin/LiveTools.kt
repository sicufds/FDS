package app.fds.plugin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.fds.CageRuntime
import app.fds.core.cage.NotificationFrame
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.files.FsGuard
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** 正在运行的插件才能用下面几个工具。智能体的清单里没有它们，硬调也到不了这里。 */
private fun desk(): LiveDesk = LiveDesk.now?.takeIf { it.subject == CageRuntime.caller()?.subject } ?: throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "只有正在运行的插件能用")
private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun path(vararg more: String) = buildJsonObject { put("type", "object"); put("properties", buildJsonObject { for (k in listOf("path") + more) put(k, buildJsonObject { put("type", "string"); put("maxLength", 300) }) })
    put("required", buildJsonArray { add(JsonPrimitive("path")) }); put("additionalProperties", false) }

/** 用户同意之后，这次运行里可以连续看当前这个应用。画面本身不从这里走，见 [LiveDesk]。 */
internal class WatchTool(private val c: Context) : Tool {
    override val descriptor = ToolDescriptor(id = "screen.watch", version = 1, name = "连续看屏幕", description = "插件连续看当前应用的画面，直到运行结束。",
        inputSchema = buildJsonObject { put("type", "object"); put("properties", buildJsonObject { }); put("additionalProperties", false) },
        risk = RiskLevel.MEDIUM, requiredCapabilities = emptySet(), approval = ApprovalMode.NEVER, timeoutMs = 10_000, readOnly = true)
    override fun describeAction(arguments: JsonObject) = "连续看「" + CageRuntime.visibleApps().orEmpty().joinToString("、") { CageRuntime.appName(c, it) }.ifEmpty { "当前应用" } + "」的画面，直到插件停止"
    override fun execute(arguments: JsonObject): JsonObject {
        val d = desk(); val apps = CageRuntime.visibleApps()
        if (apps.isNullOrEmpty() || !CageRuntime.touchAllowed()) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "前面的应用换了，请重新开始")
        d.allow(apps)
        // 这里只有应用名，没有画面内容
        return NotificationFrame.markClear(buildJsonObject { put("watching", true) })
    }
}

/**
 * 用手指按屏幕：按住不放、连点。权限和 screen.swipe 一样，这里是用户同意的那一步；
 * 按住之后的每次移动由 [LiveDesk] 按同一份权限再判断。
 */
internal class HoldTool : Tool {
    override val descriptor = ToolDescriptor(id = "screen.hold", version = 1, name = "按住屏幕", description = "插件用手指按住屏幕，可以移动，直到松开；或者连点。",
        inputSchema = buildJsonObject { put("type", "object"); put("properties", buildJsonObject { put("at", buildJsonObject { put("type", "string"); put("maxLength", 200) })
            for (k in listOf("times", "ms", "gap")) put(k, buildJsonObject { put("type", "integer") }) }); put("required", buildJsonArray { add(JsonPrimitive("at")) }); put("additionalProperties", false) },
        risk = RiskLevel.HIGH, requiredCapabilities = setOf(app.fds.core.tool.Capability.ACCESSIBILITY_TOUCH), approval = ApprovalMode.ALWAYS, timeoutMs = 10_000, readOnly = false)
    private fun points(a: JsonObject) = a.text("at").split(';').map { p -> p.split(',').let { app.fds.tools.screen.Strokes.P(it[0].toInt(), it[1].toInt()) } }
    override fun describeAction(arguments: JsonObject): String { val n = arguments.text("times").toIntOrNull() ?: 0; val p = points(arguments); val at = p.joinToString("、") { "（${it.x}，${it.y}）" }
        return if (n > 0) (if (p.size > 1) "${p.size} 根手指" else "") + "点屏幕位置$at" + (if (n > 1) "，连点 $n 下" else "") else "按住屏幕位置$at，可以在这个应用里移动，直到松开" }
    override fun execute(arguments: JsonObject): JsonObject {
        val d = desk(); val s = app.fds.tools.screen.FdsAccessibilityService.instance ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "无障碍服务没有运行")
        val pkg = s.rootInActiveWindow?.packageName?.toString().orEmpty()
        if (pkg.isNotEmpty() && app.fds.tools.screen.ScreenPrivacy.isProtected(pkg)) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "前面的应用受保护，不能操作")
        val p = points(arguments); val n = arguments.text("times").toIntOrNull() ?: 0
        if (n > 0) { if (!s.tapMany(p.map { it.x to it.y }, n, arguments.text("ms").toLong(), arguments.text("gap").toLong())) throw ToolException(ErrorCodes.EXECUTION_FAILED, "没有点下去，多半是你碰了屏幕") }
        else try { d.holding(s, p, CageRuntime.held(), CageRuntime.visibleApps().orEmpty()) } catch (e: app.fds.tools.screen.HeldFingers.Lost) { throw ToolException(ErrorCodes.EXECUTION_FAILED, e.message.orEmpty()) }
        return buildJsonObject { put("ok", true) }
    }
}

/** 用户同意之后，这次运行里可以知道他的手指在当前应用的哪里按下、松开，或者和他同时操作。位置本身不从这里走，见 [LiveDesk]。 */
internal class TouchTool(private val c: Context) : Tool {
    override val descriptor = ToolDescriptor(id = "screen.touch", version = 1, name = "感知手指", description = "插件知道用户的手指在当前应用的哪里按下、松开，或者和用户的手同时操作。",
        inputSchema = buildJsonObject { put("type", "object"); put("properties", buildJsonObject { put("mode", buildJsonObject { put("type", "string"); put("enum", buildJsonArray { add(JsonPrimitive("observe")); add(JsonPrimitive("together")) }) }) }); put("additionalProperties", false) },
        risk = RiskLevel.MEDIUM, requiredCapabilities = emptySet(), approval = ApprovalMode.NEVER, timeoutMs = 10_000, readOnly = true)
    override fun describeAction(arguments: JsonObject): String { val apps = CageRuntime.visibleApps().orEmpty().joinToString("、") { CageRuntime.appName(c, it) }.ifEmpty { "当前应用" }
        return if (arguments.text("mode") == "together") "在「$apps」里和你的手同时操作。这段时间你的触摸由 FDS 转给应用，插件停止就恢复" else "知道你的手指在「$apps」里哪里按下、松开，直到插件停止。打字时不看" }
    override fun execute(arguments: JsonObject): JsonObject {
        val d = desk(); val apps = CageRuntime.visibleApps()
        if (apps.isNullOrEmpty() || !CageRuntime.touchAllowed()) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "前面的应用换了，请重新开始")
        d.allowTouch(apps); return NotificationFrame.markClear(buildJsonObject { put("ok", true) })
    }
}

/** 读成一张图。说明可以直接给用户看。 */
internal fun readPicture(f: File): Frame {
    if (f.length() > 20L * 1024 * 1024) throw ToolException(ErrorCodes.EXECUTION_FAILED, "图片超过 20 MB")
    val raw = f.readBytes(); val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(raw, 0, raw.size, o)
    if (o.outWidth <= 0) throw ToolException(ErrorCodes.EXECUTION_FAILED, "认不出这种图片")
    if (o.outWidth.toLong() * o.outHeight > 16_000_000) throw ToolException(ErrorCodes.EXECUTION_FAILED, "图片太大，最多 1600 万像素")
    val b = BitmapFactory.decodeByteArray(raw, 0, raw.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888; inPremultiplied = false }) ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "认不出这种图片")
    val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
    for (i in px.indices) px[i] = Frame.flip(px[i]) or (px[i] and (255 shl 24))
    return Frame(b.width, b.height, px, PngScale.read(raw)).also { b.recycle() }
}

/** 从手机文件里读一张图，给插件拿去在画面里找。 */
internal class PictureReadTool(private val c: Context) : Tool {
    override val descriptor = ToolDescriptor(id = "fs.picture_read", version = 1, name = "读取图片", description = "插件读一张图片，用来在画面里找它。", inputSchema = path(),
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(), approval = ApprovalMode.NEVER, timeoutMs = 20_000, readOnly = true)
    override fun describeAction(arguments: JsonObject) = "读取图片：" + arguments.text("path")
    override fun execute(arguments: JsonObject): JsonObject {
        val d = desk(); val f = FsGuard.resolveRead(c, arguments.text("path"))
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "文件不存在，或者这是文件夹")
        return buildJsonObject { put("picture", d.keep(readPicture(f))) }
    }
}

/** 把剪下来的图存成新的 PNG，下次运行还能用。不覆盖已有文件。 */
internal class PictureWriteTool(private val c: Context) : Tool {
    override val descriptor = ToolDescriptor(id = "fs.picture_write", version = 1, name = "保存图片", description = "插件把剪下来的一块画面存成图片。", inputSchema = path("picture"),
        risk = RiskLevel.MEDIUM, requiredCapabilities = emptySet(), approval = ApprovalMode.NEVER, timeoutMs = 20_000, readOnly = false)
    override fun describeAction(arguments: JsonObject) = "保存图片：" + arguments.text("path")
    override fun execute(arguments: JsonObject): JsonObject {
        val p = desk().picture(arguments.text("picture").toIntOrNull() ?: 0) ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这张图")
        val f = FsGuard.resolve(c, arguments.text("path"))
        if (!f.name.endsWith(".png", true)) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "文件名要以 .png 结尾")
        if (f.exists()) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "已经有同名文件，换个名字")
        val b = Bitmap.createBitmap(IntArray(p.w * p.h) { Frame.flip(p.px[it]) or (255 shl 24) }, p.w, p.h, Bitmap.Config.ARGB_8888)
        val png = PngScale.write(ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray(), p.scale); b.recycle()
        f.parentFile?.let { check(it.isDirectory || it.mkdirs()) { "文件夹建不了" } }
        java.nio.file.Files.newOutputStream(f.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE).use { it.write(png) }
        return buildJsonObject { put("written", f.name) }
    }
}

/** 插件的几件文件活：压缩、解压、存下用户刚选的文件、读文字。这里只管问用户和核对路径，活在 [PluginFiles] 里做。 */
internal class FilesTool(private val c: Context, id: String, name: String, private val says: (from: String, to: String, more: String) -> String, reads: Boolean, private val needs: List<String>) : Tool {
    override val descriptor = ToolDescriptor(id = id, version = 1, name = name, description = "插件用的：$name。",
        inputSchema = buildJsonObject { put("type", "object"); put("properties", buildJsonObject {
            put("paths", buildJsonObject { put("type", "array"); put("maxItems", 200); put("items", buildJsonObject { put("type", "string") }) }); for (k in listOf("to", "title")) put(k, buildJsonObject { put("type", "string"); put("maxLength", 300) }) })
            put("required", buildJsonArray { needs.forEach { add(JsonPrimitive(it)) } }); put("additionalProperties", false) },
        risk = if (reads) RiskLevel.LOW else RiskLevel.MEDIUM, requiredCapabilities = emptySet(), approval = ApprovalMode.NEVER, timeoutMs = 300_000, readOnly = reads)
    private fun paths(a: JsonObject) = (a["paths"] as? kotlinx.serialization.json.JsonArray).orEmpty().map { (it as JsonPrimitive).content }
    override fun describeAction(arguments: JsonObject) = says(paths(arguments).joinToString("、"), arguments.text("to"), arguments.text("title"))
    override fun execute(arguments: JsonObject): JsonObject {
        val from = paths(arguments).map { FsGuard.resolve(c, it).also { f -> if (!f.exists()) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这个文件：$it") } }
        val to = if ("to" in needs) FsGuard.resolve(c, arguments.text("to")) else null
        try { desk().files.go(from, to) } catch (e: IllegalStateException) { throw ToolException(ErrorCodes.EXECUTION_FAILED, e.message.orEmpty()) } catch (_: java.io.IOException) { throw ToolException(ErrorCodes.EXECUTION_FAILED, "文件没有读写成功，手机空间可能不够") }
        return buildJsonObject { put("ok", true) }
    }
    companion object {
        private fun also(from: String, more: String) = listOf(from, more).filter { it.isNotEmpty() }.joinToString("，")
        fun all(c: Context) = listOf(
            FilesTool(c, "fs.pack", "压缩文件", { f, t, m -> "压缩成 $t：" + also(f, m) }, false, listOf("to")),
            FilesTool(c, "fs.unpack", "解压文件", { f, t, m -> "解压到 $t 里的一个新文件夹：" + f.ifEmpty { "你刚选的 $m" } }, false, listOf("to")),
            FilesTool(c, "fs.keep", "存下选的文件", { _, t, m -> "把你刚选的 $m 存进 $t" }, false, listOf("to")),
            FilesTool(c, "fs.text_read", "读取文字", { f, _, _ -> "读取文件：$f" }, true, listOf("paths")))
    }
}

/** 开始攒训练图：用户同意之后，这次运行里可以一直往这一个文件夹里存画面和框。 */
internal class DatasetOpenTool(private val c: Context) : Tool {
    override val descriptor = ToolDescriptor(id = "fs.dataset_open", version = 1, name = "攒训练图", description = "插件把看到的画面和标好的框存进一个文件夹，用来训练模型。", inputSchema = path(),
        risk = RiskLevel.MEDIUM, requiredCapabilities = emptySet(), approval = ApprovalMode.NEVER, timeoutMs = 20_000, readOnly = false)
    override fun describeAction(arguments: JsonObject) = "把看到的画面一张张存进文件夹，也能改里面的框、把错的图挪开，直到插件停止：" + arguments.text("path")
    override fun execute(arguments: JsonObject): JsonObject { desk().folder(FsGuard.resolve(c, arguments.text("path"))); return buildJsonObject { put("ready", true) } }
}

/** 把一个模型文件交给模型运行模块。插件自己读不到文件内容。 */
internal class ModelOpenTool(private val c: Context) : Tool {
    override val descriptor = ToolDescriptor(id = "model.open", version = 1, name = "使用模型", description = "插件用一个模型文件在手机上识别画面。", inputSchema = path(),
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(), approval = ApprovalMode.NEVER, timeoutMs = 20_000, readOnly = true)
    override fun describeAction(arguments: JsonObject) = "使用模型文件：" + arguments.text("path")
    override fun execute(arguments: JsonObject): JsonObject {
        val d = desk(); val f = FsGuard.resolveRead(c, arguments.text("path"))
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "模型文件不存在，或者这是文件夹")
        if (f.length() !in 1..ModelRunner.MAX_FILE) throw ToolException(ErrorCodes.EXECUTION_FAILED, "模型文件是空的，或者超过 1 GB")
        d.handOver(android.os.ParcelFileDescriptor.open(f, android.os.ParcelFileDescriptor.MODE_READ_ONLY), f.length())
        return buildJsonObject { put("ready", true) }
    }
}

/** 画面是缩小过的，存成图片时把缩了几倍记在 PNG 的文字栏里，读回来才对得上。别处来的图没有这一栏，按原大小算。 */
internal object PngScale {
    private val KEY = "fds-scale".toByteArray() + 0
    fun write(png: ByteArray, scale: Float): ByteArray {
        // 最后 12 个字节是结束标记，插在它前面
        val body = "tEXt".toByteArray() + KEY + scale.toString().toByteArray(); val crc = CRC32().apply { update(body) }.value.toInt()
        val part = ByteBuffer.allocate(8 + body.size).putInt(body.size - 4).put(body).putInt(crc).array()
        return png.copyOfRange(0, png.size - 12) + part + png.copyOfRange(png.size - 12, png.size)
    }
    fun read(raw: ByteArray): Float {
        val b = ByteBuffer.wrap(raw); if (raw.size < 20 || b.getInt(0) != 0x89504E47.toInt()) return 1f
        var i = 8
        while (i + 12 <= raw.size) { val n = b.getInt(i); if (n < 0 || n > raw.size - i - 12) return 1f
            if (n > KEY.size && n < 40 && String(raw, i + 4, 4, Charsets.US_ASCII) == "tEXt" && KEY.indices.all { raw[i + 8 + it] == KEY[it] })
                return String(raw, i + 8 + KEY.size, n - KEY.size, Charsets.US_ASCII).toFloatOrNull()?.takeIf { it in 1f..8f } ?: 1f
            i += n + 12 }
        return 1f
    }
}
