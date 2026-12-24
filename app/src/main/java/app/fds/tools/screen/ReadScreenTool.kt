package app.fds.tools.screen

import android.view.accessibility.AccessibilityNodeInfo
import app.fds.core.execution.ScopedResourceContext
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * screen.read: returns the visible text of the foreground app. Read-only.
 * Skips password fields and invisible items, and refuses money-related apps.
 * Whether it may run at all is decided by the user's switch on the main screen
 * (see DeviceCapabilityChecker), not by the AI.
 */
class ReadScreenTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "screen.read",
        version = 1,
        name = "读取屏幕",
        description = "读取当前前台应用屏幕上可见的文字（不含密码框）。" +
            "需要用户事先允许。刚打开应用时内容可能还没加载好，可以稍后重试一次。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM,
        requiredCapabilities = setOf(Capability.ACCESSIBILITY_SERVICE),
        approval = ApprovalMode.NEVER,
        timeoutMs = 3_000,
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "读取当前屏幕上的文字"

    override fun execute(arguments: JsonObject): JsonObject {
        val service = FdsAccessibilityService.instance
            ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "accessibility service is not running")
        val epoch = app.fds.BridgeForeground.generation()
        val root = service.rootInActiveWindow
            ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "no screen content available yet")
        val pkg = root.packageName?.toString() ?: ""
        val notificationFrame = app.fds.core.cage.NotificationFrame.begin(service, pkg)
        val window = app.fds.BridgeForeground.stamp(root, epoch)
        val scoped = ScopedResourceContext.active()
        if (scoped && !ScopedResourceContext.allowsScreen(pkg))
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "screen package not locally authorized")
        if (!ScreenPrivacy.requestReadIfNeeded(pkg)) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "this app's screen is protected and cannot be read")
        }

        if (!app.fds.BridgeForeground.current(service, window) || ScreenPrivacy.isReadProtected(pkg))
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "窗口已变化，请重新读取。")
        val texts = ArrayList<String>()
        val state = Collector()
        collect(root, 0, false, texts, state, if (scoped) pkg else null)
        if (!app.fds.BridgeForeground.current(service, window) || ScreenPrivacy.isReadProtected(pkg)) {
            if (!scoped) FdsAccessibilityService.snapshot = emptyList()
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "读屏期间窗口或权限已变化，请重新读取。")
        }
        if (scoped) {
            if (!ScopedResourceContext.allowsScreen(pkg))
                throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "screen authorization expired or revoked")
            // Do not publish element handles to other agents through the legacy shared snapshot.
        } else FdsAccessibilityService.snapshot = state.elementNodes.toList()
        return notificationFrame.result(screenshot = false) {
            put("package", pkg)
            if (!scoped) {
                put("window_id", window.windowId)
                put("foreground_evidence", "accessibility_window_observation")
                put("instance_verified", false)
            }
            put("truncated", state.truncated)
            put("texts", buildJsonArray { for (t in texts) add(t) })
            // Texts that belong to something tappable: use these with screen.tap.
            put("tappable", buildJsonArray { for (t in state.tappable) add(t) })
            put("editable", state.editable)
            // Interactive controls, numbered. Use the number with screen.tap(element) for icons and switches.
            put("elements", JsonArray(state.elementInfos))
        }
    }

    private class Collector {
        var nodes = 0
        var chars = 0
        var truncated = false
        val tappable = LinkedHashSet<String>()
        val elementNodes = ArrayList<AccessibilityNodeInfo>()
        val elementInfos = ArrayList<JsonObject>()
        var editable = 0
    }

    private fun collect(
        node: AccessibilityNodeInfo,
        depth: Int,
        clickableAbove: Boolean,
        out: MutableList<String>,
        state: Collector,
        expectedPackage: String?
    ) {
        if (state.truncated) return
        val scoped = ScopedResourceContext.active()
        if (scoped) {
            val actualPackage = node.packageName?.toString().orEmpty()
            if (node.isPassword || actualPackage != expectedPackage || !ScopedResourceContext.allowsScreen(actualPackage)) return
        }
        if (depth > MAX_DEPTH || state.nodes >= MAX_NODES) {
            state.truncated = true
            return
        }
        state.nodes++
        val clickable = clickableAbove || node.isClickable
        if (node.isEditable && node.isVisibleToUser) state.editable++
        if (node.isVisibleToUser && !node.isPassword) {
            val text = (node.text ?: node.contentDescription)?.toString()?.trim().orEmpty()
            if (text.isNotEmpty() && (out.isEmpty() || out.last() != text)) {
                if (state.chars + text.length > MAX_CHARS) {
                    state.truncated = true
                    return
                }
                out.add(text)
                state.chars += text.length
            }
            if (text.isNotEmpty() && clickable && state.tappable.size < 100) {
                state.tappable.add(text)
            }
            if (!scoped && (node.isClickable || node.isCheckable || node.isEditable) &&
                state.elementNodes.size < MAX_ELEMENTS
            ) {
                val n = state.elementNodes.size
                state.elementNodes.add(node)
                state.elementInfos.add(
                    buildJsonObject {
                        put("n", n)
                        put("label", labelOf(node))
                        // Accessibility descriptions may contain useful text not present in the node label.
                        // Preserve the OS-supplied description; it is not app instance identity.
                        val desc = node.contentDescription?.toString()?.trim().orEmpty()
                        if (desc.isNotEmpty() && desc != labelOf(node) && node.isVisibleToUser && !node.isPassword)
                            put("accessibility_description", desc.take(120))
                        put("type", typeOf(node))
                        if (node.isCheckable) put("checked", node.isChecked)
                    }
                )
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collect(child, depth + 1, clickable, out, state, expectedPackage)
            if (state.truncated) return
        }
    }

    private fun typeOf(node: AccessibilityNodeInfo): String {
        val c = node.className?.toString() ?: ""
        return when {
            node.isEditable -> "input"
            c.contains("Switch") || c.contains("Toggle") -> "switch"
            c.contains("CheckBox") -> "checkbox"
            c.contains("RadioButton") -> "radio"
            c.contains("Button") -> "button"
            c.contains("ImageView") -> "image"
            else -> "item"
        }
    }

    /** A short name for a control: its own text, or the texts inside it, or the texts next to it. */
    private fun labelOf(node: AccessibilityNodeInfo): String {
        val own = (node.text ?: node.contentDescription)?.toString()?.trim().orEmpty()
        if (own.isNotEmpty()) return own.take(40)
        val inner = nearbyTexts(node)
        if (inner.isNotEmpty()) return inner.joinToString(" / ").take(40)
        val parent = node.parent
        if (parent != null) {
            val beside = nearbyTexts(parent)
            if (beside.isNotEmpty()) return ("旁边：" + beside.joinToString(" / ")).take(40)
        }
        return "(无文字)"
    }

    private fun nearbyTexts(root: AccessibilityNodeInfo): List<String> {
        val found = ArrayList<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 20 && found.size < 2) {
            val n = queue.removeFirst()
            visited++
            if (n !== root && n.isVisibleToUser && !n.isPassword) {
                val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                if (t.isNotEmpty()) found.add(t)
            }
            for (i in 0 until n.childCount) {
                n.getChild(i)?.let { queue.addLast(it) }
            }
        }
        return found
    }

    private companion object {
        const val MAX_ELEMENTS = 60
        const val MAX_DEPTH = 40
        const val MAX_NODES = 500
        const val MAX_CHARS = 4000
    }
}
