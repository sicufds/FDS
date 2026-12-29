package app.fds.tools.screen

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

private fun intArg(a: JsonObject, k: String): Int? = (a[k] as? JsonPrimitive)?.intOrNull
private fun labelOf(n: AccessibilityNodeInfo): String {
    val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
    return if (t.isEmpty()) "无文字的控件" else "「" + t.take(20) + "」"
}
private fun intProp(): JsonObject = buildJsonObject { put("type", "integer") }

/**
 * screen.long_press：长按。文件管理器里“长按选中文件”、聊天里“长按消息”这类操作用它。
 * 目标和 screen.tap 一样：element（screen.read 的编号）或 text（+index），或者屏幕位置 x、y。
 */
class LongPressTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "screen.long_press", version = 1, name = "长按屏幕",
        description = "长按屏幕上的控件，用来选中文件、弹出长按菜单。目标三选一：element（screen.read 的编号）、text（可配合 index）、x 和 y（屏幕像素，最后手段）。" +
            "可选 duration_ms（500~2000，默认 900）。长按后请重新读屏看出现了什么。每次都需要用户确认。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("text", buildJsonObject { put("type", "string"); put("maxLength", 100) })
                put("index", intProp()); put("element", intProp())
                put("x", intProp()); put("y", intProp()); put("duration_ms", intProp())
            })
            put("additionalProperties", false)
        },
        risk = RiskLevel.HIGH,
        requiredCapabilities = setOf(Capability.ACCESSIBILITY_TOUCH),
        approval = ApprovalMode.ALWAYS,
        timeoutMs = 7_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String {
        val pkg = FdsAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString()
        val where = if (pkg.isNullOrEmpty()) "" else "在 $pkg 里"
        val element = intArg(arguments, "element")
        if (element != null) {
            val node = FdsAccessibilityService.snapshot.getOrNull(element)
            return where + "长按" + (node?.let { labelOf(it) } ?: "第 $element 项")
        }
        val text = (arguments["text"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (text.isNotEmpty()) return where + "长按「" + text + "」"
        return where + "长按屏幕位置（" + intArg(arguments, "x") + "，" + intArg(arguments, "y") + "）"
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val service = FdsAccessibilityService.instance
            ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "accessibility service is not running")
        val root = service.rootInActiveWindow
            ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "no screen content available yet")
        val pkg = root.packageName?.toString() ?: ""
        if (ScreenPrivacy.isProtected(pkg)) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "this app is protected")
        val duration = (intArg(arguments, "duration_ms") ?: 900).coerceIn(500, 2000).toLong()
        val element = intArg(arguments, "element")
        val text = (arguments["text"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val x: Int
        val y: Int
        if (element != null) {
            val node = FdsAccessibilityService.snapshot.getOrNull(element)
                ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "no such element number, read the screen again")
            if (!node.refresh() || !node.isVisibleToUser || node.packageName?.toString() != pkg) {
                throw ToolException(ErrorCodes.EXECUTION_FAILED, "the screen changed, read the screen again")
            }
            if (node.isPassword) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "password fields cannot be pressed")
            val b = Rect(); node.getBoundsInScreen(b)
            if (b.isEmpty) throw ToolException(ErrorCodes.EXECUTION_FAILED, "the element has no position on screen")
            x = b.centerX(); y = b.centerY()
        } else if (text.isNotEmpty()) {
            val index = (intArg(arguments, "index") ?: 0).coerceIn(0, 50)
            val matches = root.findAccessibilityNodeInfosByText(text).filter { it.isVisibleToUser && !it.isPassword }
            val node: AccessibilityNodeInfo = matches.getOrNull(index)
                ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "no visible element with that text")
            val b = Rect(); node.getBoundsInScreen(b)
            if (b.isEmpty) throw ToolException(ErrorCodes.EXECUTION_FAILED, "the element has no position on screen")
            x = b.centerX(); y = b.centerY()
        } else {
            x = intArg(arguments, "x") ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "give element, text, or both x and y")
            y = intArg(arguments, "y") ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "give element, text, or both x and y")
            val m = app.fds.side.SideScreen.metrics(service)
            if (x < 0 || y < 0 || x >= m.widthPixels || y >= m.heightPixels) {
                throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "the position is outside the screen")
            }
        }
        val before = ScreenChange.snap(service, image = true)
        if (!service.tapAt(x, y, duration)) throw ToolException(ErrorCodes.EXECUTION_FAILED, if (HandWatch.busy()) HandWatch.CUT else "the long press was not accepted")
        return buildJsonObject {
            put("long_pressed", true)
            put("x", x); put("y", y)
            put("package", pkg)
            ScreenChange.report(service, before, this, "长按后界面未变化：此处可能没有长按菜单，或未按在内容上。")
        }
    }
}

/** screen.swipe：从一点滑到另一点（拖动、滑动列表到指定位置）。普通上下翻页请用 screen.scroll。 */
class SwipeTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "screen.swipe", version = 1, name = "滑动屏幕",
        description = "从 (x1,y1) 滑到 (x2,y2)（屏幕像素），可选 duration_ms（20~1500，默认 400，quick 时默认 100）。用来拖动、横向滑动、拖到指定位置；普通上下翻页请用 screen.scroll。每次都需要用户确认。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("x1", intProp()); put("y1", intProp()); put("x2", intProp()); put("y2", intProp()); put("duration_ms", intProp())
                put("quick", buildJsonObject { put("type", "boolean"); put("description", "只滑，不等画面变化，也不核对结果；准确从起点滑到终点") })
            })
            put("required", kotlinx.serialization.json.buildJsonArray {
                add(JsonPrimitive("x1")); add(JsonPrimitive("y1")); add(JsonPrimitive("x2")); add(JsonPrimitive("y2"))
            })
            put("additionalProperties", false)
        },
        risk = RiskLevel.HIGH,
        requiredCapabilities = setOf(Capability.ACCESSIBILITY_TOUCH),
        approval = ApprovalMode.ALWAYS,
        timeoutMs = 7_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String =
        "滑动屏幕位置（" + intArg(arguments, "x1") + "，" + intArg(arguments, "y1") + "）→（" + intArg(arguments, "x2") + "，" + intArg(arguments, "y2") + "）"

    override fun execute(arguments: JsonObject): JsonObject {
        val service = FdsAccessibilityService.instance
            ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "accessibility service is not running")
        val pkg = service.rootInActiveWindow?.packageName?.toString() ?: ""
        if (pkg.isNotEmpty() && ScreenPrivacy.isProtected(pkg)) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "this app is protected")
        val x1 = intArg(arguments, "x1"); val y1 = intArg(arguments, "y1")
        val x2 = intArg(arguments, "x2"); val y2 = intArg(arguments, "y2")
        if (x1 == null || y1 == null || x2 == null || y2 == null) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "give x1, y1, x2, y2")
        val m = app.fds.side.SideScreen.metrics(service)
        for ((px, py) in listOf(x1 to y1, x2 to y2)) {
            if (px < 0 || py < 0 || px >= m.widthPixels || py >= m.heightPixels) {
                throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "a position is outside the screen")
            }
        }
        val quick = (arguments["quick"] as? JsonPrimitive)?.booleanOrNull == true
        val duration = (intArg(arguments, "duration_ms") ?: if (quick) 100 else 400).coerceIn(20, 1500).toLong()
        if (quick) {
            if (!service.swipeBetween(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), duration, exact = true)) throw ToolException(ErrorCodes.EXECUTION_FAILED, if (HandWatch.busy()) HandWatch.CUT else "the swipe was not accepted")
            return buildJsonObject { put("swiped", true) }
        }
        val before = ScreenChange.snap(service, image = true)
        if (!service.swipeBetween(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), duration)) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, if (HandWatch.busy()) HandWatch.CUT else "the swipe was not accepted")
        }
        return buildJsonObject {
            put("swiped", true)
            put("package", pkg)
            ScreenChange.report(service, before, this, "滑动后界面未变化：可能已到边界，或此处不支持该方向滑动。")
        }
    }
}
