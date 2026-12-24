package app.fds.relay

import app.fds.core.execution.RequestCoordinator
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.ToolResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * Experimental adapter for direct, independently authorized tool calls only.
 * No relay or UI entry is registered yet. Resource rules are mandatory and
 * must be device-owned; composite/script tools must not be added without
 * authorization propagation to every child call.
 */
internal class LocalProofExecution(
    private val grants: LocalGrantGate,
    private val coordinator: RequestCoordinator,
    private val resourceAllowed: (String, JsonObject) -> Boolean
) {
    internal fun submit(request: LocalGrantGate.Request): ToolResult {
        fun denied() = ToolResult.Failure("local-proof-denied", ErrorCodes.TARGET_NOT_ALLOWED,
            "local proof or resource authorization denied")
        val bytes = grants.verifyAndConsume(request) ?: return denied()
        val args = try {
            val text = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
            Json.parseToJsonElement(text) as? JsonObject ?: return denied()
        } catch (_: Exception) { return denied() }
        val tool = request.tool
        val grantId = request.grantId
        val expiry = request.expiresAt
        // Explicit deny by default for aliases, composites and arbitrary scripts.
        // Only a reviewed device-owned leaf allowlist may be expanded in future.
        if (tool !in LEAF_TOOLS) return denied()
        return coordinator.submitScoped(tool, args,
            screenAllowed = { pkg -> grants.allowsScreen(grantId, expiry, pkg) }) {
            grants.isLive(grantId, tool, expiry) && resourceAllowed(tool, args)
        }
    }

    companion object {
        // Initial demonstrator: no arbitrary filesystem, network or script calls.
        private val LEAF_TOOLS = setOf("screen.read")
    }
}
