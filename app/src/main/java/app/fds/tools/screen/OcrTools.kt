package app.fds.tools.screen

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.view.Display
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** One piece of text found in a screenshot, with the middle of it in screen pixels. */
data class OcrItem(val text: String, val x: Int, val y: Int)

/** Screenshot + on-device text recognition. The picture never leaves the phone; only the recognised text is used. */
object ScreenOcr {
    /** The items found by the last screen.read_image, numbered 0..n. Used by screen.tap_point(n). */
    var lastItems: List<OcrItem>
        get() = app.fds.side.SideScreen.current()?.items ?: shared
        set(v) { val s = app.fds.side.SideScreen.current(); if (s == null) shared = v else s.items = v }
    @Volatile private var shared: List<OcrItem> = emptyList()

    val lastError = AtomicInteger(0)

    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    /** Blocks up to 5 s: call from a background thread. Returns null if Android refused (e.g. a protected screen). */
    fun capture(service: AccessibilityService): Bitmap? = app.fds.side.SideScreen.current()?.let { side ->
        // 自己的屏幕：画面从那一端直接拿，不受系统两次截图要隔一秒的限制
        lastError.set(0); val before = PairingScreenGuard.captureWindow(service)
        if (before == null) null else app.fds.side.SideScreen.shot(side)?.let { b -> if (before == PairingScreenGuard.captureWindow(service)) b else { b.recycle(); null } }
    } ?: if (app.fds.side.SideScreen.display != 0) null else app.fds.ScreenNotice.aside { app.fds.WorkingGlow.hiddenFor {
        captureRaw(service) ?: run {
            // 1.9.121：系统要求两次截图至少间隔 1 秒（错误码 3 = 太频繁），刚按完键紧接着识字就会碰到：等一下再截一次
            if (lastError.get() == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                try { Thread.sleep(1100) } catch (e: InterruptedException) { }
                captureRaw(service)
            } else null
        }
    } }

    private fun captureRaw(service: AccessibilityService): Bitmap? {
        // 用户正在内置浏览器里，可能在登录：他自己能截屏，智能体不行
        if (Build.VERSION.SDK_INT < 30 || app.fds.browse.Browser.looking) return null
        val before = PairingScreenGuard.captureWindow(service) ?: return null
        val result = CompletableFuture<Bitmap?>()
        lastError.set(0)
        service.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            service.mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    try {
                        val buffer = screenshot.hardwareBuffer
                        val hardware = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                        val copy = hardware?.copy(Bitmap.Config.ARGB_8888, false)
                        buffer.close()
                        result.complete(copy)
                    } catch (e: Exception) {
                        result.complete(null)
                    }
                }

                override fun onFailure(errorCode: Int) {
                    lastError.set(errorCode)
                    result.complete(null)
                }
            }
        )
        return try {
            val image = result.get(5, TimeUnit.SECONDS)
            if (before == PairingScreenGuard.captureWindow(service)) image else {
                image?.recycle()
                null
            }
        } catch (e: Exception) {
            null
        }
    }

    /** Blocks up to 15 s. Returns null if recognition failed. */
    fun recognize(bitmap: Bitmap): Text? {
        val result = CompletableFuture<Text?>()
        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { result.complete(it) }
            .addOnFailureListener { result.complete(null) }
        return try {
            result.get(15, TimeUnit.SECONDS)
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * screen.read_image: takes a screenshot and reads the text in it (for games and apps that give no text to
 * the accessibility service). Read-only. Refuses money-related apps. Long digit strings are masked.
 */
class ReadScreenImageTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "screen.read_image",
        version = 1,
        name = "截图识别屏幕",
        description = "对当前屏幕截图并识别上面的文字，返回每段文字的编号 n、内容和位置。" +
            "用于游戏、自绘界面等 screen.read 读不到文字的应用；需要点击时用 screen.tap_point 的编号 n。" +
            "识别需要 1~2 秒，画面快速变化时可能已经过时；没有文字的图标识别不到。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM,
        requiredCapabilities = setOf(Capability.SCREEN_IMAGE),
        approval = ApprovalMode.NEVER,
        timeoutMs = 25_000,
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "截图并识别屏幕上的文字"

    override fun execute(arguments: JsonObject): JsonObject {
        val service = FdsAccessibilityService.instance
            ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "accessibility service is not running")
        if (Build.VERSION.SDK_INT < 30) {
            throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "screenshots need Android 11 or newer")
        }
        val pkg = service.rootInActiveWindow?.packageName?.toString() ?: ""
        if (pkg.isNotEmpty() && !ScreenPrivacy.requestIfNeeded(pkg)) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "this app's screen is protected and cannot be read")
        }
        val notificationFrame = app.fds.core.cage.NotificationFrame.begin(service, pkg)
        val bitmap = ScreenOcr.capture(service)
            ?: throw ToolException(
                ErrorCodes.EXECUTION_FAILED,
                "could not take a screenshot (code " + ScreenOcr.lastError.get() + "). " +
                    "The screen may be protected by the app, or FDS's accessibility service needs to be switched off and on once."
            )
        val width = bitmap.width
        val height = bitmap.height
        val text = ScreenOcr.recognize(bitmap)
        bitmap.recycle()
        if (text == null) throw ToolException(ErrorCodes.EXECUTION_FAILED, "text recognition failed")

        val items = ArrayList<OcrItem>()
        for (block in text.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                val clean = line.text.trim().replace(Regex("\\d{6,}"), "******")
                if (clean.isEmpty()) continue
                items.add(OcrItem(clean.take(80), box.centerX(), box.centerY()))
            }
        }
        // Top to bottom, then left to right (rows within 20 px count as one row).
        val sorted = items.sortedWith(compareBy({ it.y / 20 }, { it.x })).take(MAX_ITEMS)
        ScreenOcr.lastItems = sorted
        return notificationFrame.result(screenshot = true) {
            put("package", pkg)
            put("screen_width", width)
            put("screen_height", height)
            put("count", sorted.size)
            put("items", buildJsonArray {
                for ((i, found) in sorted.withIndex()) {
                    add(buildJsonObject {
                        put("n", i)
                        put("text", found.text)
                        put("x", found.x)
                        put("y", found.y)
                    })
                }
            })
            if (sorted.isEmpty()) put("note", "no text found; the screen may have no text, or be protected")
        }
    }

    private companion object {
        const val MAX_ITEMS = 80
    }
}

/**
 * screen.tap_point: taps a spot on the screen, given as an item number from screen.read_image, or as x,y.
 * The user must approve every call (per-app grant, see OverlayApproval). Money-related apps are refused.
 */
class TapPointTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "screen.tap_point",
        version = 1,
        name = "点击屏幕位置",
        description = "点击屏幕上的一个位置。方式一：n，取自 screen.read_image 返回的编号（点那段文字的中心）。" +
            "方式二：x 和 y（屏幕像素）。二选一，每次都需要用户确认。点完后请重新识别屏幕确认结果。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("n", buildJsonObject { put("type", "integer") })
                put("x", buildJsonObject { put("type", "integer") })
                put("y", buildJsonObject { put("type", "integer") })
                put("quick", buildJsonObject { put("type", "boolean"); put("description", "只点，不等画面变化，也不核对结果；准确点在 x、y 上") })
            })
            put("additionalProperties", false)
        },
        risk = RiskLevel.HIGH,
        requiredCapabilities = setOf(Capability.ACCESSIBILITY_TOUCH),
        approval = ApprovalMode.ALWAYS,
        timeoutMs = 6_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String {
        val pkg = FdsAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString()
        val where = if (pkg.isNullOrEmpty()) "" else "在 $pkg 里"
        val n = intOf(arguments, "n")
        if (n != null) {
            val item = ScreenOcr.lastItems.getOrNull(n)
            return where + "点击「" + (item?.text ?: "第 $n 项") + "」"
        }
        return where + "点击屏幕位置（" + intOf(arguments, "x") + "，" + intOf(arguments, "y") + "）"
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val service = FdsAccessibilityService.instance
            ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "accessibility service is not running")
        val pkg = service.rootInActiveWindow?.packageName?.toString() ?: ""
        if (pkg.isNotEmpty() && ScreenPrivacy.isProtected(pkg)) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "this app is protected and cannot be tapped")
        }
        val n = intOf(arguments, "n")
        val x: Int
        val y: Int
        if (n != null) {
            val item = ScreenOcr.lastItems.getOrNull(n)
                ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "no such item number, run screen.read_image again")
            x = item.x
            y = item.y
        } else {
            x = intOf(arguments, "x") ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "give n, or both x and y")
            y = intOf(arguments, "y") ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "give n, or both x and y")
        }
        val metrics = app.fds.side.SideScreen.metrics(service)
        if (x < 0 || y < 0 || x >= metrics.widthPixels || y >= metrics.heightPixels) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "the position is outside the screen")
        }
        if ((arguments["quick"] as? JsonPrimitive)?.booleanOrNull == true) {
            if (!service.tapAt(x, y, QUICK_MS, quick = true)) throw ToolException(ErrorCodes.EXECUTION_FAILED, if (HandWatch.busy()) HandWatch.BUSY else "the tap was not accepted")
            return buildJsonObject { put("tapped", true); put("x", x); put("y", y) }
        }
        val before = ScreenChange.snap(service, image = true)
        if (!service.tapAt(service.nudged(x), service.nudged(y))) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, if (HandWatch.busy()) HandWatch.BUSY else "the tap was not accepted")
        }
        return buildJsonObject {
            put("tapped", true)
            put("x", x)
            put("y", y)
            put("package", pkg)
            ScreenChange.report(service, before, this)
        }
    }

    private fun intOf(arguments: JsonObject, key: String): Int? = (arguments[key] as? JsonPrimitive)?.intOrNull

    /** 按下多久。太短有的应用收不到，30 毫秒大约两帧。 */
    private companion object { const val QUICK_MS = 30L }
}
