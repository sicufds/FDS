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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * screen.tap_keys：在同一个页面上按顺序连按好几个键（计算器、拨号盘、数字键盘），一次做完，
 * 不用每按一个键都来回看一遍屏幕。按名字找键：键上的字或它的读屏名字要和给的完全一样（× 也认“乘”等）。
 * 有一个键找不到就停下，告诉 AI 按到了哪。密码框、受保护的应用不碰。
 */
class TapKeysTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "screen.tap_keys",
        version = 1,
        name = "连按几个键",
        description = "在当前页面按顺序连按几个键，一次做完（计算器、拨号盘、数字键盘）：keys 是键名列表，比如 [\"AC\",\"1\",\"2\",\"8\",\"×\",\"7\",\"=\"]。" +
            "键名要和键上的字一样（+ - × ÷ = . AC 都认常见写法）。有一个找不到就停下，结果里写着按到哪了；做完看结果中的屏幕变化。最多 40 个键。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("keys", buildJsonObject {
                    put("type", "array")
                    put("items", buildJsonObject { put("type", "string"); put("maxLength", 12) })
                    put("maxItems", MAX_KEYS)
                })
            })
            put("required", JsonArray(listOf(JsonPrimitive("keys"))))
            put("additionalProperties", false)
        },
        risk = RiskLevel.HIGH,
        requiredCapabilities = setOf(Capability.ACCESSIBILITY_TOUCH),
        approval = ApprovalMode.ALWAYS,
        timeoutMs = 25_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String {
        val pkg = FdsAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString()
        val where = if (pkg.isNullOrEmpty()) "" else "在 $pkg 里"
        return where + "依次按：" + keysOf(arguments).joinToString(" ").take(120)
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val keys = keysOf(arguments)
        if (keys.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "keys is empty")
        if (keys.size > MAX_KEYS) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "at most $MAX_KEYS keys")
        val service = FdsAccessibilityService.instance
            ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "accessibility service is not running")
        val first = service.rootInActiveWindow
            ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "no screen content available yet")
        val pkg = first.packageName?.toString() ?: ""
        if (ScreenPrivacy.isProtected(pkg)) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "this app is protected and cannot be tapped")

        val before = ScreenChange.snap(service, image = true)
        val pressed = ArrayList<String>()
        var stopped: String? = null
        var why = ""
        for (k in keys) {
            val root = service.rootInActiveWindow
            if (root == null || root.packageName?.toString() != pkg) { stopped = k; why = "页面换到了其他应用"; break }
            val node = find(root, k)
            if (node == null) { stopped = k; why = "屏幕上未找到该键"; break }
            if (node.isPassword) { stopped = k; why = "密码框不可操作"; break }
            if (!press(service, node)) { stopped = k; why = "按键未生效"; break }
            pressed.add(k)
            try { Thread.sleep(if (service.humanTouch()) (110L..220L).random() else 90L) } catch (e: InterruptedException) { break }
        }
        try { Thread.sleep(350) } catch (e: InterruptedException) { }
        return buildJsonObject {
            put("pressed", pressed.joinToString(" "))
            put("all_done", stopped == null)
            if (stopped != null) {
                put("stopped_at", stopped)
                put("why", why + "。已按的键不会撤回；可以 screen.elements 看看键的名字，或改用 screen.tap_point")
            }
            put("package", pkg)
            ScreenChange.report(service, before, this)
        }
    }

    private fun press(service: FdsAccessibilityService, node: AccessibilityNodeInfo): Boolean {
        val b = Rect()
        node.getBoundsInScreen(b)
        // 用户的手正在用屏幕时，走下面不碰屏幕的点法
        if (!b.isEmpty && node.isVisibleToUser && !(HandWatch.busy() && node.isClickable)) {
            if (service.humanTouch()) { if (service.humanTap(b)) return true }
            else if (service.tapAt(b.centerX(), b.centerY())) return true
        }
        var cur: AccessibilityNodeInfo? = node
        var steps = 0
        while (cur != null && steps < 4) {
            if (cur.isClickable && cur.isEnabled) return cur.guardedAction(AccessibilityNodeInfo.ACTION_CLICK)
            cur = cur.parent
            steps++
        }
        return false
    }

    private fun find(root: AccessibilityNodeInfo, key: String): AccessibilityNodeInfo? {
        val names = names(key)
        val out = ArrayList<AccessibilityNodeInfo>()
        walk(root, 0, out)
        val hits = out.filter { n -> n.isVisibleToUser && matches(n.text?.toString(), n.contentDescription?.toString(), names) }
        // 显示屏上也可能有一样的字（比如“0”）：先挑能点的那个（键本身或它外面那层能点）
        return hits.firstOrNull { clickable(it) } ?: hits.firstOrNull()
    }

    private fun clickable(n: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = n
        var steps = 0
        while (cur != null && steps < 3) {
            if (cur.isClickable) return true
            cur = cur.parent
            steps++
        }
        return false
    }

    private fun walk(n: AccessibilityNodeInfo, depth: Int, out: MutableList<AccessibilityNodeInfo>) {
        if (depth > 40 || out.size > 600) return
        out.add(n)
        for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1, out) }
    }

    private fun keysOf(arguments: JsonObject): List<String> =
        (arguments["keys"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } } ?: emptyList()

    companion object {
        const val MAX_KEYS = 40

        private val ALIASES: List<Set<String>> = listOf(
            setOf("×", "*", "x", "乘", "乘以", "乘号", "multiply", "times"),
            setOf("÷", "/", "除", "除以", "除号", "divide"),
            setOf("+", "加", "加号", "plus"),
            setOf("-", "−", "–", "减", "减号", "minus"),
            setOf("=", "等于", "等号", "equals"),
            setOf(".", "点", "小数点", "point", "decimal point"),
            setOf("ac", "c", "ce", "清除", "全部清除", "清空", "归零", "clear", "all clear"),
            setOf("%", "百分号", "百分比", "percent"),
            setOf("⌫", "退格", "backspace")
        )

        /** 一个键能认的所有名字（都转成小写）。 */
        fun names(key: String): Set<String> {
            val k = key.trim().lowercase()
            return ALIASES.firstOrNull { k in it } ?: setOf(k)
        }

        /** 键上的字或读屏名字和这些名字之一完全一样（不算包含，免得“1”按到“12”）。 */
        fun matches(text: String?, desc: String?, names: Set<String>): Boolean {
            val t = text?.trim()?.lowercase()
            val d = desc?.trim()?.lowercase()
            return (t != null && t in names) || (d != null && d in names)
        }
    }
}
