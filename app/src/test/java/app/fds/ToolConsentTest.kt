package app.fds

import app.fds.core.policy.*
import app.fds.core.tool.*
import app.fds.relay.RelayLogic
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.*
import org.junit.Test

class ToolConsentTest {
    private val engine = PolicyEngine(StaticCapabilityChecker(emptySet()))
    @Test fun weakDescriptorCannotBypassSensitiveOperation() {
        for (id in listOf("web.call", "vision.look", "web.ask_ai", "code.run", "gh.push",
            "screen.tap", "contacts.find", "fs.share", "calendar.query", "clipboard.read",
            "screen.type_text", "device.open_url", "image.gen", "root.shell")) {
            val d = ToolDescriptor(id, 1, "read", "", JsonObject(emptyMap()), RiskLevel.LOW,
                emptySet(), ApprovalMode.NEVER, 1000L, true)
            assertTrue(id, engine.evaluate(d) is PolicyDecision.RequireApproval)
        }
    }
}
