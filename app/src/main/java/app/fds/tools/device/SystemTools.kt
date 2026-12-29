package app.fds.tools.device

import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.screen.FdsAccessibilityService
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

private fun intArg(arguments: JsonObject, key: String): Int? = (arguments[key] as? JsonPrimitive)?.intOrNull
private fun strArg(arguments: JsonObject, key: String): String? = (arguments[key] as? JsonPrimitive)?.contentOrNull

private fun objectSchema(props: JsonObject, required: List<String>): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", props)
    put("required", buildJsonArray { for (r in required) add(r) })
    put("additionalProperties", false)
}

/** settings.set_volume: media / ring / alarm volume as a percentage. */
class SetVolumeTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "settings.set_volume",
        version = 1,
        name = "调节音量",
        description = "设置音量百分比（0-100）。stream 只能是 media（媒体）、ring（铃声）、alarm（闹钟）。",
        inputSchema = objectSchema(
            buildJsonObject {
                put("stream", buildJsonObject { put("type", "string") })
                put("percent", buildJsonObject { put("type", "integer") })
            },
            listOf("stream", "percent")
        ),
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.SYSTEM_SETTINGS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 3_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String =
        "把${strArg(arguments, "stream")}音量调到 ${intArg(arguments, "percent")}%"

    override fun execute(arguments: JsonObject): JsonObject {
        val stream = when (strArg(arguments, "stream")) {
            "media" -> AudioManager.STREAM_MUSIC
            "ring" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            else -> throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "stream must be media, ring or alarm")
        }
        val percent = intArg(arguments, "percent")
        if (percent == null || percent < 0 || percent > 100) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "percent must be 0-100")
        }
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(stream)
        val target = Math.round(max * percent / 100f)
        try {
            am.setStreamVolume(stream, target, 0)
        } catch (e: SecurityException) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "the system refused (the phone may need Do Not Disturb access to change this)")
        }
        return buildJsonObject {
            put("requested_percent", percent)
            put("volume_now", am.getStreamVolume(stream))
            put("volume_max", max)
        }
    }
}

/** settings.set_brightness: screen brightness as a percentage. Needs the "modify system settings" permission. */
class SetBrightnessTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "settings.set_brightness",
        version = 1,
        name = "调节亮度",
        description = "设置屏幕亮度百分比（1-100），会关闭自动亮度。",
        inputSchema = objectSchema(
            buildJsonObject { put("percent", buildJsonObject { put("type", "integer") }) },
            listOf("percent")
        ),
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.SYSTEM_SETTINGS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 3_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String = "把屏幕亮度调到 ${intArg(arguments, "percent")}%"

    override fun execute(arguments: JsonObject): JsonObject {
        val percent = intArg(arguments, "percent")
        if (percent == null || percent < 1 || percent > 100) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "percent must be 1-100")
        }
        if (!Settings.System.canWrite(appContext)) {
            throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "the user has not granted 'modify system settings' to FDS")
        }
        try {
            val cr = appContext.contentResolver
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, Math.max(1, Math.round(255 * percent / 100f)))
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "the system refused the change")
        }
        return buildJsonObject {
            put("requested_percent", percent)
            put("verified", false)
        }
    }
}

/** settings.set_dnd: turn Do Not Disturb on or off. Needs "Do Not Disturb access". */
class SetDndTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "settings.set_dnd",
        version = 1,
        name = "勿扰模式",
        description = "打开或关闭勿扰模式（on=true 开启，false 关闭）。",
        inputSchema = objectSchema(
            buildJsonObject { put("on", buildJsonObject { put("type", "boolean") }) },
            listOf("on")
        ),
        risk = RiskLevel.MEDIUM,
        requiredCapabilities = setOf(Capability.SYSTEM_SETTINGS),
        approval = ApprovalMode.NEVER,
        timeoutMs = 3_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String =
        if ((arguments["on"] as? JsonPrimitive)?.booleanOrNull == true) "开启勿扰模式" else "关闭勿扰模式"

    override fun execute(arguments: JsonObject): JsonObject {
        val on = (arguments["on"] as? JsonPrimitive)?.booleanOrNull
            ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "on must be true or false")
        val nm = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) {
            throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "the user has not granted Do Not Disturb access to FDS")
        }
        try {
            nm.setInterruptionFilter(
                if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL
            )
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "the system refused the change")
        }
        return buildJsonObject {
            put("requested_on", on)
            put("verified", false)
        }
    }
}

/** clipboard.write: put text on the clipboard so it can be pasted. */
class ClipboardWriteTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "clipboard.write",
        version = 1,
        name = "写入剪贴板",
        description = "把一段文字放进剪贴板（不超过 2000 字），方便用户或后续步骤粘贴。",
        inputSchema = objectSchema(
            buildJsonObject {
                put("text", buildJsonObject {
                    put("type", "string")
                    put("maxLength", 2000)
                })
            },
            listOf("text")
        ),
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.CLIPBOARD),
        approval = ApprovalMode.NEVER,
        timeoutMs = 3_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String = "写入剪贴板"

    override fun execute(arguments: JsonObject): JsonObject {
        val text = strArg(arguments, "text") ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "text is required")
        try {
            val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("FDS", text))
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "the system refused to write the clipboard")
        }
        return buildJsonObject {
            put("written_chars", text.length)
            put("verified", false)
        }
    }
}

/**
 * clipboard.read: reads the clipboard text. Asks the user every time (the clipboard may hold passwords).
 * Android lets only the app in front (or the keyboard) read the clipboard, so this can come back empty.
 */
class ClipboardReadTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "clipboard.read",
        version = 1,
        name = "读取剪贴板",
        description = "读取剪贴板中的文字。每次都需要用户确认。Android 限制后台读取，可能读不到（available=false）。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM,
        requiredCapabilities = setOf(Capability.CLIPBOARD),
        approval = ApprovalMode.ALWAYS,
        timeoutMs = 3_000,
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "读取剪贴板中的文字"

    override fun execute(arguments: JsonObject): JsonObject {
        val ctx: Context = FdsAccessibilityService.instance ?: appContext
        val text = try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
        } catch (e: Exception) {
            null
        }
        return buildJsonObject {
            if (text.isNullOrEmpty()) {
                put("available", false)
                put("note", "empty, or Android blocked reading it from the background")
            } else {
                put("available", true)
                put("text", text.take(2000))
            }
        }
    }
}

private fun displayDescriptor(id: String, name: String, desc: String, props: JsonObject, required: List<String>) = ToolDescriptor(
    id = id, version = 1, name = name, description = desc,
    inputSchema = objectSchema(props, required),
    risk = RiskLevel.LOW,
    requiredCapabilities = setOf(Capability.SYSTEM_SETTINGS),
    approval = ApprovalMode.NEVER,
    timeoutMs = 3_000,
    readOnly = false
)

private fun requireWriteSettings(c: Context) {
    if (!Settings.System.canWrite(c)) {
        throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "the user has not granted 'modify system settings' to FDS")
    }
}

/** display.rotate: auto-rotate on/off or force an orientation (some phones ignore upside-down). */
class DisplayRotateTool(context: Context) : Tool {
    private val c = context.applicationContext
    override val descriptor = displayDescriptor(
        "display.rotate", "屏幕方向",
        "设置屏幕方向。mode：auto（跟随重力）、portrait（竖屏）、landscape（横屏，向左）、landscape_reverse（横屏，向右）、upside_down（倒置竖屏，部分手机不支持）。",
        buildJsonObject { put("mode", buildJsonObject { put("type", "string") }) }, listOf("mode")
    )

    override fun describeAction(arguments: JsonObject): String = "屏幕方向：" + strArg(arguments, "mode")

    override fun execute(arguments: JsonObject): JsonObject {
        val mode = strArg(arguments, "mode")?.trim()
        requireWriteSettings(c)
        val cr = c.contentResolver
        try {
            if (mode == "auto") {
                Settings.System.putInt(cr, Settings.System.ACCELEROMETER_ROTATION, 1)
            } else {
                val rot = when (mode) {
                    "portrait" -> 0
                    "landscape" -> 1
                    "upside_down" -> 2
                    "landscape_reverse" -> 3
                    else -> throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "mode must be auto, portrait, landscape, landscape_reverse or upside_down")
                }
                Settings.System.putInt(cr, Settings.System.ACCELEROMETER_ROTATION, 0)
                Settings.System.putInt(cr, Settings.System.USER_ROTATION, rot)
            }
        } catch (e: ToolException) {
            throw e
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "the system refused the change")
        }
        return buildJsonObject { put("mode", mode ?: ""); put("verified", false) }
    }
}

/** display.font_scale: system font size, 0.85 - 1.5. */
class DisplayFontScaleTool(context: Context) : Tool {
    private val c = context.applicationContext
    override val descriptor = displayDescriptor(
        "display.font_scale", "字体大小",
        "设置系统字体大小倍数（0.85-1.5，1.0 为标准）。",
        buildJsonObject { put("scale", buildJsonObject { put("type", "number") }) }, listOf("scale")
    )

    override fun describeAction(arguments: JsonObject): String = "系统字体大小 x" + (arguments["scale"] as? JsonPrimitive)?.contentOrNull

    override fun execute(arguments: JsonObject): JsonObject {
        val v = (arguments["scale"] as? JsonPrimitive)?.contentOrNull?.toFloatOrNull()
        if (v == null || v < 0.85f || v > 1.5f) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "scale must be 0.85-1.5")
        requireWriteSettings(c)
        try {
            Settings.System.putFloat(c.contentResolver, Settings.System.FONT_SCALE, v)
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "the system refused the change")
        }
        return buildJsonObject { put("scale", v.toDouble()); put("verified", false) }
    }
}

/** display.screen_timeout: how long until the screen turns off. */
class DisplayTimeoutTool(context: Context) : Tool {
    private val c = context.applicationContext
    override val descriptor = displayDescriptor(
        "display.screen_timeout", "息屏时间",
        "设置多久无操作后自动息屏，seconds 取 15-1800。",
        buildJsonObject { put("seconds", buildJsonObject { put("type", "integer") }) }, listOf("seconds")
    )

    override fun describeAction(arguments: JsonObject): String = "息屏时间 " + intArg(arguments, "seconds") + " 秒"

    override fun execute(arguments: JsonObject): JsonObject {
        val s = intArg(arguments, "seconds")
        if (s == null || s < 15 || s > 1800) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "seconds must be 15-1800")
        requireWriteSettings(c)
        try {
            Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT, s * 1000)
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "the system refused the change")
        }
        return buildJsonObject { put("seconds", s); put("verified", false) }
    }
}

/**
 * display.color_mode: color inversion / grayscale. Android only lets apps change this with a special permission
 * (granted through Shizuku or root). Without it the tool says so, and the AI can open the accessibility page instead.
 */
class DisplayColorModeTool(context: Context) : Tool {
    private val c = context.applicationContext
    override val descriptor = displayDescriptor(
        "display.color_mode", "屏幕颜色模式",
        "颜色反转或黑白屏。mode：normal（恢复）、invert（颜色反转）、gray（黑白）。需要高级权限；没有时会返回原因，" +
            "此时可改用 device.open_settings(accessibility) 打开页面，再用屏幕工具点击“颜色反转/颜色校正”。",
        buildJsonObject { put("mode", buildJsonObject { put("type", "string") }) }, listOf("mode")
    )

    override fun describeAction(arguments: JsonObject): String = "屏幕颜色：" + strArg(arguments, "mode")

    override fun execute(arguments: JsonObject): JsonObject {
        val mode = strArg(arguments, "mode")?.trim()
        if (mode != "normal" && mode != "invert" && mode != "gray") {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "mode must be normal, invert or gray")
        }
        if (c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            throw ToolException(
                ErrorCodes.CAPABILITY_UNAVAILABLE,
                "FDS has no permission to change this directly. Use root.settings_put if root is ready " +
                    "(secure accessibility_display_inversion_enabled / accessibility_display_daltonizer_enabled), " +
                    "or open the accessibility settings page and tap it."
            )
        }
        try {
            val cr = c.contentResolver
            Settings.Secure.putInt(cr, "accessibility_display_inversion_enabled", if (mode == "invert") 1 else 0)
            Settings.Secure.putInt(cr, "accessibility_display_daltonizer_enabled", if (mode == "gray") 1 else 0)
            if (mode == "gray") Settings.Secure.putInt(cr, "accessibility_display_daltonizer", 0)
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "the system refused the change")
        }
        return buildJsonObject { put("mode", mode); put("verified", false) }
    }
}
