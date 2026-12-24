package app.fds.tools.screen

import android.accessibilityservice.AccessibilityService
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** screen.back: presses the system Back button once. */
class BackTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "screen.back",
        version = 1,
        name = "返回",
        description = "按一下系统的返回键，回到上一个页面。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.ACCESSIBILITY_TOUCH),
        approval = ApprovalMode.NEVER,
        timeoutMs = 6_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String = "按返回键"

    override fun execute(arguments: JsonObject): JsonObject {
        val service = FdsAccessibilityService.instance
            ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "accessibility service is not running")
        if (app.fds.core.execution.ScopedResourceContext.active()) {
            val pkg = service.rootInActiveWindow?.packageName?.toString().orEmpty()
            if (ScreenPrivacy.isProtected(pkg) || !app.fds.core.execution.ScopedResourceContext.allowsScreen(pkg))
                throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "当前应用未授权")
            val pressed = service.guardedGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            return buildJsonObject { put("pressed", pressed) }
        }
        val before = ScreenChange.snap(service)
        val done = service.guardedGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
        return buildJsonObject {
            put("pressed", done)
            if (done) ScreenChange.report(service, before, this, "按了返回，界面没变：可能已经在最上一层，或者这个页面拦住了返回键。")
            else put("verified", false)
        }
    }
}
