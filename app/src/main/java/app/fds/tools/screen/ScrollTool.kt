package app.fds.tools.screen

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
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** screen.scroll: scrolls the first scrollable area on the screen down or up by one page. */
class ScrollTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "screen.scroll",
        version = 1,
        name = "滑动屏幕",
        description = "把屏幕上第一个可滚动区域向下（看后面的内容）或向上（看前面的内容）滚动一页。" +
            "direction 只能是 down 或 up。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("direction", buildJsonObject {
                    put("type", "string")
                    put("maxLength", 4)
                })
            })
            put("required", buildJsonArray { add("direction") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.ACCESSIBILITY_TOUCH),
        approval = ApprovalMode.NEVER,
        timeoutMs = 6_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String =
        "滑动屏幕：" + directionOf(arguments)

    override fun execute(arguments: JsonObject): JsonObject {
        val direction = directionOf(arguments)
        val action = when (direction) {
            "down" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            "up" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            else -> throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "direction must be down or up")
        }
        val service = FdsAccessibilityService.instance
            ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "accessibility service is not running")
        val root = service.rootInActiveWindow
            ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "no screen content available yet")
        val pkg = root.packageName?.toString() ?: ""
        val scoped = app.fds.core.execution.ScopedResourceContext.active()
        if (ScreenPrivacy.isProtected(pkg) || (scoped && !app.fds.core.execution.ScopedResourceContext.allowsScreen(pkg))) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "this app is protected")
        }
        val area = findScrollable(root, 0, intArrayOf(0))
            ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "nothing scrollable on the screen")
        if (scoped) {
            if (area.packageName?.toString() != pkg || service.rootInActiveWindow?.packageName?.toString() != pkg ||
                !app.fds.core.execution.ScopedResourceContext.allowsScreen(pkg))
                throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "应用已切换")
            val scrolled = area.guardedAction(action)
            return buildJsonObject { put("scrolled", scrolled) }
        }
        val before = ScreenChange.snap(service, image = true)
        var done = false
        if (service.humanTouch() && !HandWatch.busy()) {
            val b = android.graphics.Rect()
            area.getBoundsInScreen(b)
            if (!b.isEmpty) done = service.humanSwipe(b, direction == "down")
        }
        if (!done) done = area.guardedAction(action)
        return buildJsonObject {
            put("scrolled", done)
            if (done) ScreenChange.report(service, before, this, "无法继续滚动：可能已到" + (if (direction == "down") "底" else "顶") + "，请勿继续向该方向滚动。目标不在本页时，请更换入口或使用搜索。")
            else put("verified", false)
        }
    }

    private fun findScrollable(node: AccessibilityNodeInfo, depth: Int, count: IntArray): AccessibilityNodeInfo? {
        if (depth > 40 || count[0] >= 500) return null
        count[0]++
        if (node.isVisibleToUser && node.isScrollable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findScrollable(child, depth + 1, count)
            if (found != null) return found
        }
        return null
    }

    private fun directionOf(arguments: JsonObject): String =
        ((arguments["direction"] as? JsonPrimitive)?.contentOrNull ?: "").lowercase()
}
