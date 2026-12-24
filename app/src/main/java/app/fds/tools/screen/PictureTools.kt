package app.fds.tools.screen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Base64
import app.fds.core.cage.NotificationFrame
import app.fds.core.tool.*
import app.fds.tools.device.CodeWorkspace
import app.fds.tools.files.FsGuard
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream

/**
 * 把图片交给已配对的外部 AI。图在工具执行时就编码好，和那一个结果对象绑在一起；
 * 交付检查通过后才取出来，之后文件再怎么变都不影响。不进日志，不落盘，取一次就没了。
 */
internal object Pictures {
    const val MAX_CHARS = 900_000
    private const val MAX_FILE = 40L * 1024 * 1024
    private const val MAX_EDGE = 30_000
    private val bound = ArrayList<Triple<java.lang.ref.WeakReference<JsonObject>, String, String>>()

    /** 只在外部 AI 调用时才编码。编码不了返回说明，由调用方报错。 */
    fun bind(result: JsonObject, bytes: ByteArray, side: Int?): JsonObject {
        if (!app.fds.RemoteCaller.active) return result
        val (data, mime) = encode(bytes, side) ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "图片没能编码，可以把 max_side 调小再试。")
        synchronized(bound) {
            bound.removeAll { it.first.get() == null }
            if (bound.size >= 4) bound.removeAt(0)
            bound.add(Triple(java.lang.ref.WeakReference(result), data, mime))
        }
        return result
    }
    /** 必须是同一个结果对象；被扣留、替换过的结果取不到图。 */
    fun take(result: JsonObject): Pair<String, String>? = synchronized(bound) {
        bound.firstOrNull { it.first.get() === result }?.also { bound.remove(it) }?.let { it.second to it.third }
    }

    fun side(a: JsonObject): Int? = (a["max_side"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toInt()

    fun read(c: Context, path: String): ByteArray {
        val f = if (path.startsWith("files/")) CodeWorkspace.resolve(c, path) else FsGuard.resolve(c, path)
        if (!f.isFile) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "图片不存在：$path")
        if (f.length() > MAX_FILE) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "图片超过 40 MB，先缩小再看。")
        return f.readBytes()
    }
    fun size(b: ByteArray): Pair<Int, Int>? = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        .also { BitmapFactory.decodeByteArray(b, 0, b.size, it) }.let { o -> (o.outWidth to o.outHeight).takeIf { o.outWidth in 1..MAX_EDGE && o.outHeight in 1..MAX_EDGE } }

    /** 返回 (base64, 类型)；怎么缩都太大时返回空。小图按整数倍放大，方便看清像素。 */
    fun encode(b: ByteArray, asked: Int?): Pair<String, String>? = try {
        val (w, h) = requireNotNull(size(b)); val longest = maxOf(w, h)
        var side = (asked ?: 1024).coerceIn(256, 1600)
        fun out(p: Bitmap, png: Boolean) = ByteArrayOutputStream().let { o ->
            p.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 85, o); Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP) }
        fun jpeg(): String {
            // 先按 2 的倍数粗缩着读，大图不会整张进内存
            var s = 1; while (longest / (s * 2) >= side) s *= 2
            val raw = BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = s })
            val k = minOf(1f, side.toFloat() / maxOf(raw.width, raw.height))
            // 透明底变白底，JPEG 没有透明
            val flat = Bitmap.createBitmap((raw.width * k).toInt().coerceAtLeast(1), (raw.height * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(flat).apply { drawColor(android.graphics.Color.WHITE)
                drawBitmap(raw, null, android.graphics.Rect(0, 0, flat.width, flat.height), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)) }
            raw.recycle()
            return out(flat, false).also { flat.recycle() }
        }
        if (longest <= 256) {
            val small = BitmapFactory.decodeByteArray(b, 0, b.size); val k = (side / longest).coerceIn(1, 16)
            (out(Bitmap.createScaledBitmap(small, w * k, h * k, false), true) to "image/png").takeIf { it.first.length <= MAX_CHARS }
        } else {
            var data = jpeg()
            while (data.length > MAX_CHARS && side > 256) { side = side * 3 / 4; data = jpeg() }
            (data to "image/jpeg").takeIf { data.length <= MAX_CHARS }
        }
    } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
}

/**
 * screen.capture：截取当前屏幕存进自己的工作区。截图前后各查一次窗口，露出通知、横幅、锁屏或无法确认时不存。
 * 这是窗口层面的检查，不能证明图里绝对没有通知内容（例如应用自己页面里显示的）。
 * readOnly 指不改变手机上的东西；写入工作区这一项由 ToolEffects 归为 D1，权限以那里为准。
 */
class ScreenCaptureTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "screen.capture", version = 1, name = "截图",
        description = "截取当前屏幕，存进工作区并返回路径（files/screenshots/…）。外部 AI 会同时收到这张图；手机里的 AI 再用 vision.look 看。" +
            "要看布局、颜色、图形时用它；只要文字用 screen.read，要点击用 screen.elements。画面里露出通知时不会截。",
        inputSchema = buildJsonObject { put("type", "object"); put("properties", buildJsonObject {
            put("max_side", buildJsonObject { put("type", "integer"); put("description", "回传图片的最长边像素，256-1600，默认 1024；存下来的是原尺寸") })
        }); put("additionalProperties", false) },
        risk = RiskLevel.MEDIUM, requiredCapabilities = setOf(Capability.SCREEN_IMAGE), approval = ApprovalMode.NEVER, timeoutMs = 15_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "截取当前屏幕并存进工作区"

    override fun execute(arguments: JsonObject): JsonObject {
        val service = FdsAccessibilityService.instance ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "无障碍服务没有运行")
        if (Build.VERSION.SDK_INT < 30) throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "截图需要 Android 11 或更高版本")
        val pkg = service.rootInActiveWindow?.packageName?.toString().orEmpty()
        if (pkg.isNotEmpty() && !ScreenPrivacy.requestIfNeeded(pkg)) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "这个应用的画面受保护，不能截图")
        val frame = NotificationFrame.begin(service, pkg)
        val shot = ScreenOcr.capture(service) ?: throw ToolException(ErrorCodes.EXECUTION_FAILED,
            "没截到（${ScreenOcr.lastError.get()}）。页面可能禁止截图、正在切换、处于分屏或开着对话框，稍等再试；仍不行就用 screen.read 读文字。")
        try {
            if (NotificationFrame.visible(frame.result(screenshot = true) {})) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED,
                "画面里露出了通知，或无法确认没有通知，所以没有截。先 screen.back 收起通知栏，或等几秒横幅消失后再截。")
            val name = "files/screenshots/shot_" + java.text.SimpleDateFormat("MMdd_HHmmss_SSS", java.util.Locale.US).format(java.util.Date()) + ".jpg"
            val f = CodeWorkspace.resolve(context, name)
            f.parentFile!!.mkdirs()
            val bytes = ByteArrayOutputStream().also { shot.compress(Bitmap.CompressFormat.JPEG, 88, it) }.toByteArray()
            f.writeBytes(bytes)
            val data = buildJsonObject { put("path", name); put("package", pkg); put("width", shot.width); put("height", shot.height) }
            return Pictures.bind(NotificationFrame.markClear(data), bytes, Pictures.side(arguments))
        } finally { shot.recycle() }
    }
}

/** image.view：把手机上的一张图交给已配对的外部 AI 看。只读；手机里的 AI 用 vision.look。 */
class ImageViewTool(private val context: Context) : Tool {
    override val descriptor = ToolDescriptor(
        id = "image.view", version = 1, name = "查看图片",
        description = "把一张图直接返回给外部 AI 看。path 填工作区的 files/… 或手机存储路径（如 Download/a.png）。手机里的 AI 请用 vision.look。",
        inputSchema = buildJsonObject { put("type", "object"); put("properties", buildJsonObject {
            put("path", buildJsonObject { put("type", "string") })
            put("max_side", buildJsonObject { put("type", "integer"); put("description", "最长边像素，256-1600，默认 1024；很小的图会放大") })
        }); put("required", JsonArray(listOf(JsonPrimitive("path")))); put("additionalProperties", false) },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(), approval = ApprovalMode.NEVER, timeoutMs = 10_000, readOnly = true
    )

    private fun path(a: JsonObject) = (a["path"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    override fun describeAction(arguments: JsonObject): String = "查看图片 " + path(arguments).take(120)

    override fun execute(arguments: JsonObject): JsonObject {
        val path = path(arguments)
        val bytes = Pictures.read(context, path)
        val (w, h) = Pictures.size(bytes) ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "这不是能打开的图片，或尺寸过大：$path")
        return Pictures.bind(buildJsonObject { put("path", path); put("width", w); put("height", h); put("bytes", bytes.size) }, bytes, Pictures.side(arguments))
    }
}
