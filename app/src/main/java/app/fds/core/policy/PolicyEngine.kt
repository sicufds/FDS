package app.fds.core.policy

import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.ToolDescriptor

interface CapabilityChecker {
    fun isAvailable(capability: Capability): Boolean

    /** 不可用时给一句人话说明原因和修法（比如“无障碍服务出故障了，关掉再打开”）；没有就是 null。 */
    fun explain(capability: Capability): String? = null
}

class StaticCapabilityChecker(private val available: Set<Capability>) : CapabilityChecker {
    override fun isAvailable(capability: Capability): Boolean = capability in available
}

sealed interface PolicyDecision {
    data object Allow : PolicyDecision
    data class RequireApproval(val reason: String) : PolicyDecision
    data class Deny(val code: String, val message: String) : PolicyDecision
}

/**
 * Local policy is authoritative. The decision is computed from the tool's own
 * descriptor only: the caller's request (including its arguments) is never an input,
 * so a caller has no way to lower a tool's risk or skip approval.
 */
class PolicyEngine(private val capabilities: CapabilityChecker) {

    fun evaluate(descriptor: ToolDescriptor): PolicyDecision {
        val missing = descriptor.requiredCapabilities.filterNot { capabilities.isAvailable(it) }
        if (missing.isNotEmpty()) {
            val why = missing.mapNotNull { capabilities.explain(it) }.distinct()
            return PolicyDecision.Deny(
                ErrorCodes.CAPABILITY_UNAVAILABLE,
                "Required capability not available: " + missing.joinToString { it.name } +
                    (if (why.isEmpty()) "" else "。" + why.joinToString(" "))
            )
        }
        if (ToolConsent.each(descriptor.id)) {
            return PolicyDecision.RequireApproval("per-call consent")
        }
        if (descriptor.approval == ApprovalMode.ALWAYS) {
            return PolicyDecision.RequireApproval("tool always requires approval")
        }
        if (descriptor.risk == RiskLevel.HIGH) {
            return PolicyDecision.RequireApproval("high-risk tool")
        }
        return PolicyDecision.Allow
    }
}
