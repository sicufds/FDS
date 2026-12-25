package app.fds.tools.device

import app.fds.tools.screen.guardedGlobalAction

import android.accessibilityservice.AccessibilityService
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.screen.FdsAccessibilityService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

// Small, low-risk helpers. None of these sends anything or pays for anything: where a human decision is
// needed (making a call, sending a text, saving an event) they only PREPARE it and the user presses the button.

internal fun schemaOf(props: JsonObject, required: List<String> = emptyList()): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", props)
    if (required.isNotEmpty()) put("required", buildJsonArray { for (r in required) add(r) })
    put("additionalProperties", false)
}

internal fun strProp(max: Int): JsonObject = buildJsonObject {
    put("type", "string")
    put("maxLength", max)
}

private fun intProp(): JsonObject = buildJsonObject { put("type", "integer") }

internal fun strOf(a: JsonObject, key: String): String? = (a[key] as? JsonPrimitive)?.contentOrNull
private fun intOfArg(a: JsonObject, key: String): Int? = (a[key] as? JsonPrimitive)?.intOrNull

internal fun quickDescriptor(
    id: String,
    name: String,
    description: String,
    schema: JsonObject,
    readOnly: Boolean = false,
    capability: Capability = Capability.LAUNCH_APPS
) = ToolDescriptor(
    id = id,
    version = 1,
    name = name,
    description = description,
    inputSchema = schema,
    risk = RiskLevel.LOW,
    requiredCapabilities = setOf(capability),
    approval = ApprovalMode.NEVER,
    timeoutMs = 15_000,
    readOnly = readOnly
)

private fun launchIntent(context: Context, intent: Intent) {
    if (app.fds.side.SideScreen.launch(context, intent)) return
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "no app on this phone can handle this")
    } catch (e: Exception) {
        throw ToolException(ErrorCodes.EXECUTION_FAILED, "the system refused the launch request")
    }
}

/** device.get_info: time, battery, network and which app is in front. */
class GetInfoTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = quickDescriptor(
        "device.get_info", "查看手机状态",
        "查看现在的日期时间、电量、是否在充电、网络类型、以及前台是哪个应用。",
        schemaOf(buildJsonObject { }),
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "查看手机状态"

    override fun execute(arguments: JsonObject): JsonObject {
        val battery = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val network = try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            when {
                caps == null -> "none"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
                else -> "other"
            }
        } catch (e: Exception) {
            "unknown"
        }
        val front = FdsAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString()
        return buildJsonObject {
            put("time", SimpleDateFormat("yyyy-MM-dd HH:mm EEEE", Locale.CHINA).format(Date()))
            if (level >= 0 && scale > 0) put("battery_percent", level * 100 / scale)
            put("charging", charging)
            put("network", network)
            if (!front.isNullOrEmpty()) put("foreground_app", front)
        }
    }
}

/** device.open_url: opens a web link (http/https only) in the browser. */
class OpenUrlTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = quickDescriptor(
        "device.open_url", "打开网页",
        "在手机上装的浏览器应用里打开一个网址给用户看，会占用户的屏幕（只支持 http 和 https）。你自己要看网页、点、填，用内置浏览器 browser.open。",
        schemaOf(buildJsonObject { put("url", strProp(500)) }, listOf("url"))
    )

    override fun describeAction(arguments: JsonObject): String = "打开网页：" + (strOf(arguments, "url") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val url = strOf(arguments, "url")?.trim().orEmpty()
        val uri = Uri.parse(url)
        if ((uri.scheme != "http" && uri.scheme != "https") || uri.host.isNullOrEmpty()) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "only http and https links are allowed")
        }
        launchIntent(appContext, Intent(Intent.ACTION_VIEW, uri))
        return buildJsonObject {
            put("launch_requested", true)
            put("verified", false)
        }
    }
}

/** device.open_settings: opens one of the phone's settings pages (the user or screen tools then do the rest). */
class OpenSettingsTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    private val pages = linkedMapOf(
        "wifi" to Settings.ACTION_WIFI_SETTINGS,
        "bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,
        "display" to Settings.ACTION_DISPLAY_SETTINGS,
        "sound" to Settings.ACTION_SOUND_SETTINGS,
        "battery" to Intent.ACTION_POWER_USAGE_SUMMARY,
        "apps" to Settings.ACTION_APPLICATION_SETTINGS,
        "storage" to Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
        "location" to Settings.ACTION_LOCATION_SOURCE_SETTINGS,
        "airplane" to Settings.ACTION_AIRPLANE_MODE_SETTINGS,
        "date" to Settings.ACTION_DATE_SETTINGS,
        "accessibility" to Settings.ACTION_ACCESSIBILITY_SETTINGS,
        "developer" to Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS,
        "about" to Settings.ACTION_DEVICE_INFO_SETTINGS,
        "main" to Settings.ACTION_SETTINGS
    )

    override val descriptor = quickDescriptor(
        "device.open_settings", "打开系统设置页",
        "打开手机的某个设置页面。page 可选：" + pages.keys.joinToString("、") +
            "。Android 不允许应用直接开关 WLAN、蓝牙等，打开页面后可用屏幕工具点击。",
        schemaOf(buildJsonObject { put("page", strProp(30)) }, listOf("page"))
    )

    override fun describeAction(arguments: JsonObject): String = "打开设置页：" + (strOf(arguments, "page") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val action = pages[strOf(arguments, "page")?.trim()]
            ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "unknown page, choose one of: " + pages.keys.joinToString(","))
        launchIntent(appContext, Intent(action))
        return buildJsonObject {
            put("launch_requested", true)
            put("verified", false)
        }
    }
}

/** alarm.set: sets a clock alarm. */
class SetAlarmTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = quickDescriptor(
        "alarm.set", "设闹钟",
        "在系统时钟里设一个闹钟（hour 0-23，minute 0-59，label 可选）。",
        schemaOf(
            buildJsonObject {
                put("hour", intProp())
                put("minute", intProp())
                put("label", strProp(60))
            },
            listOf("hour", "minute")
        )
    )

    override fun describeAction(arguments: JsonObject): String =
        "设闹钟 " + intOfArg(arguments, "hour") + ":" + (intOfArg(arguments, "minute") ?: 0).toString().padStart(2, '0')

    override fun execute(arguments: JsonObject): JsonObject {
        val hour = intOfArg(arguments, "hour")
        val minute = intOfArg(arguments, "minute")
        if (hour == null || minute == null || hour !in 0..23 || minute !in 0..59) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "hour must be 0-23 and minute 0-59")
        }
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, minute)
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        strOf(arguments, "label")?.takeIf { it.isNotBlank() }?.let { intent.putExtra(AlarmClock.EXTRA_MESSAGE, it) }
        launchIntent(appContext, intent)
        return buildJsonObject {
            put("requested", true)
            // Whether the clock app really saved it cannot be confirmed; check in the clock app.
            put("verified", false)
        }
    }
}

/** timer.set: starts a countdown timer. */
class SetTimerTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = quickDescriptor(
        "timer.set", "设倒计时",
        "在系统时钟里开始一个倒计时（seconds 为 1 到 86400）。",
        schemaOf(buildJsonObject { put("seconds", intProp()) }, listOf("seconds"))
    )

    override fun describeAction(arguments: JsonObject): String = "设倒计时 " + intOfArg(arguments, "seconds") + " 秒"

    override fun execute(arguments: JsonObject): JsonObject {
        val seconds = intOfArg(arguments, "seconds")
        if (seconds == null || seconds !in 1..86_400) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "seconds must be 1-86400")
        }
        launchIntent(
            appContext,
            Intent(AlarmClock.ACTION_SET_TIMER)
                .putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        )
        return buildJsonObject {
            put("requested", true)
            put("verified", false)
        }
    }
}

/** phone.dial: opens the dialer with a number filled in. It does NOT place the call. */
class DialTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = quickDescriptor(
        "phone.dial", "拨号（不会直接打出）",
        "打开拨号界面并填好号码，由用户自己按拨出键。不会自动打电话。",
        schemaOf(buildJsonObject { put("number", strProp(24)) }, listOf("number"))
    )

    override fun describeAction(arguments: JsonObject): String = "打开拨号界面：" + (strOf(arguments, "number") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val number = strOf(arguments, "number")?.trim().orEmpty()
        if (!Regex("^[+0-9*# -]{3,24}$").matches(number)) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "that does not look like a phone number")
        }
        launchIntent(appContext, Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number))))
        return buildJsonObject {
            put("dialer_opened", true)
            put("call_placed", false)
        }
    }
}

/** sms.compose: opens the messaging app with a draft. It does NOT send anything. */
class ComposeSmsTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = quickDescriptor(
        "sms.compose", "写短信草稿（不会直接发送）",
        "打开短信应用并填好收件人和内容，由用户自己按发送。不会自动发送。",
        schemaOf(
            buildJsonObject {
                put("number", strProp(24))
                put("text", strProp(500))
            },
            listOf("number", "text")
        )
    )

    override fun describeAction(arguments: JsonObject): String = "给 " + (strOf(arguments, "number") ?: "") + " 写短信草稿"

    override fun execute(arguments: JsonObject): JsonObject {
        val number = strOf(arguments, "number")?.trim().orEmpty()
        if (!Regex("^[+0-9*# -]{3,24}$").matches(number)) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "that does not look like a phone number")
        }
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number)))
            .putExtra("sms_body", strOf(arguments, "text") ?: "")
        launchIntent(appContext, intent)
        return buildJsonObject {
            put("draft_opened", true)
            put("sent", false)
        }
    }
}

/** calendar.add_event: opens the calendar's "new event" page with the details filled in. The user saves it. */
class AddCalendarEventTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = quickDescriptor(
        "calendar.add_event", "新建日程（由用户保存）",
        "打开日历的新建日程页并填好内容，由用户自己点保存。start 格式必须是“年-月-日 时:分”，如 2026-11-08 15:30（按手机本地时间）；duration_minutes 可选，默认 60。",
        schemaOf(
            buildJsonObject {
                put("title", strProp(100))
                put("start", strProp(20))
                put("duration_minutes", intProp())
            },
            listOf("title", "start")
        )
    )

    override fun describeAction(arguments: JsonObject): String =
        "新建日程「" + (strOf(arguments, "title") ?: "") + "」" + (strOf(arguments, "start") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val title = strOf(arguments, "title")?.trim().orEmpty()
        val start = try {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { isLenient = false }
                .parse(strOf(arguments, "start")?.trim().orEmpty())
        } catch (e: Exception) {
            null
        } ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "start must look like 2026-11-08 15:30")
        val minutes = intOfArg(arguments, "duration_minutes") ?: 60
        if (title.isEmpty() || minutes !in 1..1440) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "need a title and a duration of 1-1440 minutes")
        }
        val begin = start.time
        val intent = Intent(Intent.ACTION_INSERT)
            .setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, title)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, begin + minutes * 60_000L)
        launchIntent(appContext, intent)
        return buildJsonObject {
            put("editor_opened", true)
            put("saved", false)
        }
    }
}

/** screen.wait: just waits (up to 10 s), e.g. for an app or a page to finish loading. */
class WaitTool : Tool {
    override val descriptor = quickDescriptor(
        "screen.wait", "等待几秒",
        "等待指定秒数（1 到 10），用于等应用或页面加载完。",
        schemaOf(buildJsonObject { put("seconds", intProp()) }, listOf("seconds")),
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "等待 " + intOfArg(arguments, "seconds") + " 秒"

    override fun execute(arguments: JsonObject): JsonObject {
        val seconds = intOfArg(arguments, "seconds")
        if (seconds == null || seconds !in 1..10) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "seconds must be 1-10")
        }
        try {
            Thread.sleep(seconds * 1000L)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return buildJsonObject { put("waited_seconds", seconds) }
    }
}

/** screen.nav: Home, Recents, pull down the notification shade or quick settings. Needs the touch switch. */
class NavTool : Tool {
    private val actions = linkedMapOf(
        "home" to AccessibilityService.GLOBAL_ACTION_HOME,
        "recents" to AccessibilityService.GLOBAL_ACTION_RECENTS,
        "notifications" to AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS,
        "quick_settings" to AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
    )

    override val descriptor = quickDescriptor(
        "screen.nav", "系统导航",
        "按系统导航：action 可选 home（回桌面）、recents（最近任务）、notifications（下拉通知栏）、quick_settings（快捷设置）。",
        schemaOf(buildJsonObject { put("action", strProp(20)) }, listOf("action")),
        capability = Capability.ACCESSIBILITY_TOUCH
    )

    override fun describeAction(arguments: JsonObject): String = "系统导航：" + (strOf(arguments, "action") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val code = actions[strOf(arguments, "action")?.trim()]
            ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "action must be one of: " + actions.keys.joinToString(","))
        val service = FdsAccessibilityService.instance
            ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "accessibility service is not running")
        val done = service.guardedGlobalAction(code)
        return buildJsonObject {
            put("performed", done)
            put("verified", false)
        }
    }
}

/** Scratchpad that lives for one conversation: lets the AI keep findings (prices, options) across many steps. */
object TaskNotes {
    private val sb = StringBuilder()
    const val MAX = 6000

    @Synchronized
    fun append(text: String) {
        if (sb.isNotEmpty()) sb.append('\n')
        sb.append(text.trim())
        if (sb.length > MAX) sb.delete(0, sb.length - MAX)
    }

    @Synchronized
    fun read(): String = sb.toString()

    @Synchronized
    fun clear() = sb.setLength(0)
}

/** notes.write: save a finding for later steps. */
class NotesWriteTool : Tool {
    override val descriptor = quickDescriptor(
        "notes.write", "记笔记",
        "把中间结果记到任务笔记里（如各个应用查到的价格、车次、候选项），后面可以用 notes.read 读回来对比。一次一小段，写清楚来源。",
        schemaOf(buildJsonObject { put("text", strProp(600)) }, listOf("text"))
    )

    override fun describeAction(arguments: JsonObject): String = "记一条笔记"

    override fun execute(arguments: JsonObject): JsonObject {
        val text = strOf(arguments, "text")?.takeIf { it.isNotBlank() }
            ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "text is empty")
        TaskNotes.append(text)
        return buildJsonObject { put("saved", true); put("total_chars", TaskNotes.read().length) }
    }
}

/** notes.read: read everything saved so far. */
class NotesReadTool : Tool {
    override val descriptor = quickDescriptor(
        "notes.read", "读笔记", "读出任务笔记里记下的全部内容，用来汇总、对比各个来源的结果。",
        schemaOf(buildJsonObject { }), readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "读取笔记"

    override fun execute(arguments: JsonObject): JsonObject =
        buildJsonObject { put("notes", TaskNotes.read().ifEmpty { "（还没有笔记）" }) }
}

/** Mini tools the AI writes for the user: one self-contained web page, shown inside FDS without network access. */
object WebTools {
    fun dir(context: Context): java.io.File = java.io.File(context.filesDir, "webtools").apply { mkdirs() }

    fun safeName(raw: String): String =
        raw.trim().replace(Regex("[^\\w\\u4e00-\\u9fa5-]"), "_").take(20).ifEmpty { "tool" }

    fun list(context: Context): List<java.io.File> =
        dir(context).listFiles { f -> f.extension == "html" }?.sortedBy { it.name } ?: emptyList()
}

/** webtool.create: save a small single-page tool (HTML + CSS + JavaScript). */
class CreateWebToolTool(private val context: Context) : Tool {
    override val descriptor = quickDescriptor(
        "webtool.create", "做小工具",
        "为用户做一个简单的小工具（计算器、记账、倒计时、清单等）：写成一个完整的单页 HTML（样式和脚本都写在里面，不要引用外部网址，不需要联网），保存后用户在 FDS 的 「我的」→ 我的工具 里打开。同名会覆盖。小工具不能访问手机功能，也不能联网。用户的数据和进度一定要存进 localStorage，退出再进来要能接着用：计时器/倒计时存「开始时刻」而不是剩余秒数，打开时按当前时间算出进度。",
        schemaOf(
            buildJsonObject { put("name", strProp(20)); put("html", strProp(60000)) },
            listOf("name", "html")
        )
    )

    override fun describeAction(arguments: JsonObject): String = "保存小工具：" + (strOf(arguments, "name") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val name = WebTools.safeName(strOf(arguments, "name") ?: "")
        val html = strOf(arguments, "html")?.takeIf { it.contains("<", ignoreCase = true) }
            ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "html is empty or not a page")
        try {
            java.io.File(WebTools.dir(context), "$name.html").writeText(html)
        } catch (e: Exception) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "could not save the tool")
        }
        return buildJsonObject { put("saved_as", name); put("where", "FDS 「我的」→ 我的工具") }
    }
}

/** device.open_app_info: opens one app's info page in system settings (where "force stop" and permissions are). */
class OpenAppInfoTool(context: Context) : Tool {
    private val appContext = context.applicationContext
    private val packageRe = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")

    override val descriptor = quickDescriptor(
        "device.open_app_info", "打开应用信息页",
        "打开某个应用在系统设置里的“应用信息”页（package 是包名，先用 device.list_apps 查准确包名）。强行停止、清除缓存、权限都在这个页面里，打开后用屏幕工具点击对应按钮。",
        schemaOf(buildJsonObject { put("package", strProp(120)) }, listOf("package"))
    )

    override fun describeAction(arguments: JsonObject): String = "打开应用信息页：" + (strOf(arguments, "package") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val pkg = strOf(arguments, "package")?.trim().orEmpty()
        if (!packageRe.matches(pkg)) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "not a valid package name")
        launchIntent(appContext, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
        return buildJsonObject { put("launch_requested", true); put("verified", false) }
    }
}

/** stage.effect: 在桌面最上层放一层不挡手指的氛围特效。需要用户在「工具」页打开「桌面特效」。 */
class StageEffectTool(private val context: Context) : Tool {
    override val descriptor = quickDescriptor(
        "stage.effect", "桌面特效",
        "在屏幕上放氛围特效（不挡手指，几秒后自动消失）。effect 可选 sakura（樱花）、snow（落雪）、stars（星光）、fireworks（烟花）、glow（氛围光）；seconds 2 到 20；text 可选，一句不超过 24 字的横幅。",
        schemaOf(
            buildJsonObject {
                put("effect", strProp(20))
                put("seconds", intProp())
                put("text", strProp(24))
            },
            listOf("effect")
        )
    )

    override fun describeAction(arguments: JsonObject): String = "桌面特效：" + (strOf(arguments, "effect") ?: "")

    override fun execute(arguments: JsonObject): JsonObject {
        val prefs = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("allow_stage", false)) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "用户没有打开「桌面特效」开关")
        }
        val err = app.fds.stage.Stage.show(
            context,
            strOf(arguments, "effect") ?: "",
            intOfArg(arguments, "seconds") ?: 8,
            strOf(arguments, "text")
        )
        if (err != null) throw ToolException(ErrorCodes.EXECUTION_FAILED, err)
        return buildJsonObject { put("shown", true) }
    }
}
