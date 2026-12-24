package app.fds.core.tool

import kotlinx.serialization.json.JsonObject

/** How dangerous a tool is. Defined by FDS code only, never by the caller. */
enum class RiskLevel { LOW, MEDIUM, HIGH }

/** Whether the user must approve each call. Defined by FDS code only. */
enum class ApprovalMode { NEVER, ALWAYS }

/** Things the device must be able to do before a tool can run. */
enum class Capability { ACCESSIBILITY_SERVICE, ACCESSIBILITY_INPUT, ACCESSIBILITY_TOUCH, LAUNCH_APPS,
    SYSTEM_SETTINGS, CLIPBOARD, NOTIFICATIONS, SCREEN_IMAGE, SHIZUKU }

data class ToolDescriptor(
    val id: String,
    val version: Int,
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val risk: RiskLevel,
    val requiredCapabilities: Set<Capability>,
    val approval: ApprovalMode,
    val timeoutMs: Long,
    val readOnly: Boolean
)

data class ToolCall(
    val requestId: String,
    val toolId: String,
    val arguments: JsonObject
)

sealed interface ToolResult {
    val requestId: String

    data class Success(override val requestId: String, val data: JsonObject) : ToolResult
    data class Failure(override val requestId: String, val code: String, val message: String) : ToolResult
    /** grants：用户选「本次任务」时可以一并放行的范围；空 = 只能逐次确认。由 Core 给出，调用方不能改写。 */
    data class PendingApproval(override val requestId: String, val summary: String, val grants: Set<app.fds.core.cage.Grant> = emptySet(), val cageAsk: Boolean = false) : ToolResult
    data class Denied(override val requestId: String) : ToolResult
}

/** Stable error codes. Agents may rely on these strings. */
object ErrorCodes {
    const val UNKNOWN_TOOL = "unknown_tool"
    const val INVALID_REQUEST = "invalid_request"
    const val INVALID_ARGUMENTS = "invalid_arguments"
    const val CAPABILITY_UNAVAILABLE = "capability_unavailable"
    const val EXECUTION_FAILED = "execution_failed"
    const val TARGET_NOT_FOUND = "target_not_found"
    const val TARGET_NOT_ALLOWED = "target_not_allowed"
}
