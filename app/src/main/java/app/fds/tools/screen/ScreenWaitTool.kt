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
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.add

/**
 * screen.wait_for：等屏幕变化。等别的应用生成图片/视频、等下载、等加载时用，不用自己一遍遍 screen.read。
 * 三种等法：appears=某段文字出现；gone=某段文字消失（比如“生成中”“排队中”）；都不写=等到屏幕文字连续 stable 秒没变化。
 */
class ScreenWaitTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "screen.wait_for", version = 1, name = "等待屏幕变化",
        description = "等当前应用的屏幕出现变化，省得反复读屏幕。appears：等这段文字出现；gone：等这段文字消失（如“生成中”“排队”）；" +
            "两个都不写：等屏幕文字连续 stable 秒（默认 6）不再变化。timeout：最多等多少秒（默认 60，最多 170；生成视频可以设 170 再重复调用）。" +
            "返回 met=是否等到、屏幕上的部分文字。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("appears", buildJsonObject { put("type", "string"); put("maxLength", 100) })
                put("gone", buildJsonObject { put("type", "string"); put("maxLength", 100) })
                put("stable", buildJsonObject { put("type", "integer") })
                put("timeout", buildJsonObject { put("type", "integer") })
            })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW,
        requiredCapabilities = setOf(Capability.ACCESSIBILITY_SERVICE),
        approval = ApprovalMode.NEVER,
        timeoutMs = 190_000,
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String {
        val a = (arguments["appears"] as? JsonPrimitive)?.contentOrNull
        val g = (arguments["gone"] as? JsonPrimitive)?.contentOrNull
        return when {
            !a.isNullOrBlank() -> "等屏幕出现「$a」"
            !g.isNullOrBlank() -> "等屏幕上的「$g」消失"
            else -> "等屏幕稳定下来"
        }
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val service = FdsAccessibilityService.instance
            ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "accessibility service is not running")
        val appears = (arguments["appears"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val gone = (arguments["gone"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val stableNeed = (((arguments["stable"] as? JsonPrimitive)?.longOrNull ?: 6L).coerceIn(2L, 60L)) * 1000
        val timeout = (((arguments["timeout"] as? JsonPrimitive)?.longOrNull ?: 60L).coerceIn(3L, 170L)) * 1000
        val start = System.currentTimeMillis()
        var lastSig = ""
        var stableSince = start
        var texts: List<String> = emptyList()
        var pkg = ""
        var met = false
        var reason = "timeout"
        var clear = true
        var observed = false
        while (System.currentTimeMillis() - start < timeout) {
            val root = service.rootInActiveWindow
            if (root != null) {
                pkg = root.packageName?.toString() ?: ""
                if (ScreenPrivacy.isReadProtected(pkg)) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "this app's screen is protected")
                if (!app.fds.core.cage.NotificationFrame.nodes(service, pkg)) clear = false
                texts = readTexts(root)
                observed = true
                if (!app.fds.core.cage.NotificationFrame.nodes(service, pkg)) clear = false
                val joined = texts.joinToString("\n")
                if (appears.isNotEmpty()) {
                    if (joined.contains(appears, ignoreCase = true)) { met = true; reason = "appeared"; break }
                } else if (gone.isNotEmpty()) {
                    if (!joined.contains(gone, ignoreCase = true)) { met = true; reason = "gone"; break }
                } else {
                    if (joined != lastSig) { lastSig = joined; stableSince = System.currentTimeMillis() }
                    else if (System.currentTimeMillis() - stableSince >= stableNeed) { met = true; reason = "stable"; break }
                }
            }
            try { Thread.sleep(2000) } catch (e: InterruptedException) {
                Thread.currentThread().interrupt(); throw ToolException(ErrorCodes.EXECUTION_FAILED, "stopped")
            }
        }
        val out = buildJsonObject {
            put("met", met)
            put("reason", reason)
            put("waited_seconds", (System.currentTimeMillis() - start) / 1000)
            put("package", pkg)
            put("texts", buildJsonArray { for (t in texts.take(40)) add(t.take(80)) })
            if (!met) put("note", "超时了，还没等到。可以再调用一次继续等，或先 screen.read 看看是不是卡住/需要用户处理（登录、付费、验证码）。")
        }
        return if (observed && clear) app.fds.core.cage.NotificationFrame.markClear(out) else out
    }

    private fun readTexts(root: AccessibilityNodeInfo): List<String> {
        val out = ArrayList<String>()
        fun rec(n: AccessibilityNodeInfo, d: Int) {
            if (d > 40 || out.size >= 600) return
            if (n.isVisibleToUser && !n.isPassword && !n.isEditable) {
                val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                if (t.isNotEmpty() && (out.isEmpty() || out.last() != t)) out.add(t)
            }
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                rec(c, d + 1)
            }
        }
        rec(root, 0)
        return out
    }
}
