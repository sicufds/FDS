package app.fds.tools.screen

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import app.fds.BridgeForeground
import app.fds.core.execution.ScopedResourceContext
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * screen.tap: taps something on screen, either by its text or by its element number from screen.read.
 * The user must approve EVERY call (see OverlayApproval for the per-app grant).
 * Password fields and money-related apps are refused. A successful result means "the tap was
 * delivered", not "it did what you expected".
 */
class TapTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "screen.tap",
        version = 1,
        name = "点击屏幕",
        description = "点击屏幕上的控件。方式一：text，取自 screen.read 的 tappable 文字（有多个相同文字时用 index，从 0 开始）。" +
            "方式二：element，取自 screen.read 的 elements 中的编号 n，适合没有文字的开关和图标。" +
            "二选一，每次点击都需要用户确认。按 text 点时，屏幕上暂时看不到会自动往下滚着找（最多 6 屏），不用自己先滚。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("text", buildJsonObject {
                    put("type", "string")
                    put("maxLength", 100)
                })
                put("index", buildJsonObject { put("type", "integer") })
                put("element", buildJsonObject { put("type", "integer") })
            })
            put("additionalProperties", false)
        },
        risk = RiskLevel.HIGH,
        requiredCapabilities = setOf(Capability.ACCESSIBILITY_TOUCH),
        approval = ApprovalMode.ALWAYS,
        timeoutMs = 15_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String {
        val pkg = FdsAccessibilityService.instance?.rootInActiveWindow?.packageName?.toString()
        val where = if (pkg.isNullOrEmpty()) "" else "在 $pkg 里"
        val element = elementOf(arguments)
        if (element != null) {
            val node = FdsAccessibilityService.snapshot.getOrNull(element)
            val label = node?.let { describeNode(it) } ?: "第 $element 项"
            return where + "点击" + label
        }
        val index = indexOf(arguments)
        val nth = if (index > 0) "（第 ${index + 1} 个）" else ""
        return where + "点击「" + textOf(arguments) + "」" + nth
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val text = textOf(arguments)
        val element = elementOf(arguments)
        val index = indexOf(arguments)
        if (element == null && text.isEmpty()) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "give either text or element")
        }
        if (index < 0 || index > 50) {
            throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "index must be between 0 and 50")
        }
        val service = FdsAccessibilityService.instance
            ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "accessibility service is not running")
        val epoch = BridgeForeground.generation()
        val root = service.rootInActiveWindow
            ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "no screen content available yet")
        if (ScopedResourceContext.active()) return scopedTap(arguments, service, root, epoch)
        val pkg = root.packageName?.toString() ?: ""
        if (ScreenPrivacy.isProtected(pkg)) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "this app is protected and cannot be tapped")
        }

        val node: AccessibilityNodeInfo
        var matchCount = 1
        var scrolledToFind = 0
        var popupClosed = ""
        if (element != null) {
            val snapshot = FdsAccessibilityService.snapshot
            val saved = snapshot.getOrNull(element)
                ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "no such element number, read the screen again（element 是 screen.read 的编号；screen.elements 的编号要用 screen.tap_point 的 n）")
            // 先记下它叫什么（屏幕变了以后就读不到了）
            val label = try { describeNode(saved).trim() } catch (e: Exception) { "" }
            // 1.9.101：重新找的时候用控件自己的文字（或它里面的文字），不要用带「」（控件）的描述去搜，那样永远搜不到
            val raw = try { ((saved.text ?: saved.contentDescription)?.toString()?.trim()).takeUnless { it.isNullOrEmpty() } ?: deepText(saved) } catch (e: Exception) { "" }
            val homeSnapshot = app.fds.AppLaunch.isSystemHome(service, pkg)
            val originalText = if (homeSnapshot) saved.text?.toString() else null
            val originalDescription = if (homeSnapshot) saved.contentDescription?.toString() else null
            // refresh() returns false if the screen changed and the element is gone.
            if (!saved.refresh() || !saved.isVisibleToUser || saved.packageName?.toString() != pkg) {
                // Launcher icons can share the same label across instances. A stale snapshot must
                // never be rebound to a different icon with matching text.
                if (homeSnapshot) throw ToolException(ErrorCodes.EXECUTION_FAILED, "桌面实例控件已变化，重新读取桌面；不要按同名图标替代。")
                // 屏幕局部变了（弹出提示条、网页刷新）：按原来的名字在现在的屏幕上再找一次，只有一个就点它
                val again = if (raw.length in 1..60) try {
                    root.findAccessibilityNodeInfosByText(raw).filter { it.isVisibleToUser && !it.isPassword && describeNode(it).trim() == label }
                        .ifEmpty { findByLabel(root, raw).filter { deepText(it) == raw || (it.text ?: it.contentDescription)?.toString()?.trim() == raw } }
                } catch (e: Exception) { emptyList() } else emptyList()
                if (again.size != 1) throw ToolException(ErrorCodes.EXECUTION_FAILED,
                    "the screen changed" + (if (label.isNotEmpty()) " (element $element was \"" + label.take(40) + "\")" else "") +
                        ", read the screen again; if it keeps changing, tap by text instead of number（element 是 screen.read 的编号；screen.elements 的编号要用 screen.tap_point 的 n）")
                node = again[0]
            } else {
                if (homeSnapshot && (saved.text?.toString() != originalText || saved.contentDescription?.toString() != originalDescription))
                    throw ToolException(ErrorCodes.EXECUTION_FAILED, "桌面图标标签或实例描述已变化，重新读取。")
                node = saved
            }
        } else {
            var matches = root.findAccessibilityNodeInfosByText(text)
                .filter { it.isVisibleToUser && !it.isPassword }
            if (matches.isEmpty()) {
                // 系统的文字搜索常常搜不到网页里的按钮：再按 screen.read 列给 AI 的控件名字找一次
                matches = FdsAccessibilityService.snapshot.filter { n ->
                    try {
                        n.refresh() && n.isVisibleToUser && !n.isPassword && n.packageName?.toString() == pkg &&
                            (describeNode(n).contains(text, ignoreCase = true) || deepText(n).contains(text, ignoreCase = true))
                    } catch (e: Exception) { false }
                }
            }
            // 1.9.101：两行字的按钮（「实时终端 / AI 正在执行的每一步」）、Compose 合并过的按钮：文字在子节点里，整棵树再找一次，别急着往下滚
            if (matches.isEmpty()) matches = findByLabel(root, text)
            // 1.9.110：找不到时先看是不是被弹窗挡住了（只点白名单：跳过、以后再说、关闭…，不替用户同意任何东西）
            if (matches.isEmpty()) PopupGuard.dismiss(service)?.let { d ->
                popupClosed = d
                try { Thread.sleep(600) } catch (e: InterruptedException) { }
                service.rootInActiveWindow?.let { now ->
                    matches = now.findAccessibilityNodeInfosByText(text).filter { it.isVisibleToUser && !it.isPassword }
                    if (matches.isEmpty()) matches = findByLabel(now, text)
                }
            }
            // 1.9.62：看不到就自己往下滚着找（弱模型常在这里来回试很多步）
            var scrolls = 0
            var stuck = 0
            while (matches.isEmpty() && scrolls < 8) {
                val cur = service.rootInActiveWindow ?: break
                val sc = largestScrollable(cur) ?: break
                val sigBefore = ScreenChange.signature(service)
                // 和 screen.scroll 一样：能像手指一样滑就滑（有些列表只认手势），不行再发滚动指令
                var ok = false
                if (service.humanTouch() && !HandWatch.busy()) {
                    val b = Rect(); sc.getBoundsInScreen(b)
                    if (!b.isEmpty) ok = service.humanSwipe(b, true)
                }
                if (!ok) ok = sc.guardedAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                if (!ok) break
                scrolls++
                try { Thread.sleep(700) } catch (e: InterruptedException) { }
                // 有的页面第一下只是收起顶部标题栏，内容没动：连续两次没变化才算到底
                if (ScreenChange.signature(service) == sigBefore) { if (++stuck >= 2) break } else stuck = 0
                val now = service.rootInActiveWindow ?: break
                matches = now.findAccessibilityNodeInfosByText(text).filter { it.isVisibleToUser && !it.isPassword }
                if (matches.isEmpty()) matches = findByLabel(now, text)
            }
            if (matches.isEmpty() && scrolls > 0) {
                // 滚到底时动画可能还没停：再等一下，最后找一次
                try { Thread.sleep(600) } catch (e: InterruptedException) { }
                service.rootInActiveWindow?.let { now ->
                    matches = now.findAccessibilityNodeInfosByText(text).filter { it.isVisibleToUser && !it.isPassword }
                    if (matches.isEmpty()) matches = findByLabel(now, text)
                }
            }
            if (matches.isEmpty()) {
                throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "no visible element with that text" +
                    (if (scrolls > 0) " (scrolled down $scrolls screens and still not found)" else ""))
            }
            if (scrolls > 0) scrolledToFind = scrolls
            if (index >= matches.size) {
                throw ToolException(
                    ErrorCodes.TARGET_NOT_FOUND,
                    "only " + matches.size + " matching elements, index is out of range"
                )
            }
            // 1.9.108：文字完全一样的排前面（以前点「开始基础测试」可能点到旁边包含这段字的另一个控件）
            // 1.9.111：整页大容器里也「含有」这段字，而且它们和按钮一样没有自己的文字：以前排不出先后，点到了容器正中心（算上里面的字）
            // 现在：文字（含里面的字）完全一样的优先，再挑面积最小的（真正的按钮）
            val want = text.trim()
            matches = matches.sortedWith(compareBy<AccessibilityNodeInfo>(
                { n -> if ((n.text ?: n.contentDescription)?.toString()?.trim() == want || (try { deepText(n) } catch (e: Exception) { "" }).trim() == want) 0 else 1 },
                { n -> val r = android.graphics.Rect(); n.getBoundsInScreen(r); r.width().toLong() * r.height().toLong() }
            ))
            matchCount = matches.size
            node = matches[index]
        }
        if (node.isPassword) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "password fields cannot be tapped")
        }

        val before = ScreenChange.snap(service, image = true)
        val target = clickableSelfOrParent(node)
        var method = "click"
        var done = false
        // 用户的手正在用屏幕：先用不碰屏幕的点法，两边互不打断
        if (service.humanTouch() && !HandWatch.busy()) {
            // Like a finger: somewhere inside the element, not always the exact middle.
            val b = Rect()
            node.getBoundsInScreen(b)
            if (!b.isEmpty && node.isVisibleToUser) {
                done = service.humanTap(b)
                if (done) method = "gesture"
            }
        }
        if (!done) {
            done = target?.guardedAction(AccessibilityNodeInfo.ACTION_CLICK) ?: false
            if (done && before != null) {
                // 网页里的按钮常常“接受了点击却没反应”：界面没变就再像手指一样点一下它的中间
                val halted = try { Thread.sleep(700); false } catch (e: InterruptedException) { Thread.currentThread().interrupt(); true }   // 按了停止就不再补点
                // 开关和勾选框不补点：第一下可能已经生效，再点就拨回去了。结果由下面的变化说明交给 AI 判断
                val toggles = node.isCheckable || target?.isCheckable == true
                if (!halted && !toggles && ScreenChange.untouched(service, before)) {
                    val b = Rect()
                    node.getBoundsInScreen(b)
                    if (!b.isEmpty && node.isVisibleToUser && service.tapAt(b.centerX(), b.centerY())) method = "click+gesture"
                }
            }
        }
        if (!done) {
            // No normal click on offer (custom-drawn controls): tap the middle of it, like a finger.
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.isEmpty) {
                throw ToolException(ErrorCodes.EXECUTION_FAILED, "the element has no position on screen")
            }
            method = "gesture"
            done = service.tapAt(bounds.centerX(), bounds.centerY())
        }
        if (!done) {
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "the tap was not accepted")
        }
        return buildJsonObject {
            put("tapped", true)
            put("method", method)
            put("matches", matchCount)
            if (scrolledToFind > 0) put("scrolled_to_find", scrolledToFind)
            if (popupClosed.isNotEmpty()) put("popup_closed", "已关闭遮挡的弹窗（点击「" + popupClosed + "」）")
            put("package", pkg)
            ScreenChange.report(service, before, this)
        }
    }

    // Scoped calls cannot reuse the global node cache, scroll, dismiss popups, inject a
    // gesture, or retry a delivered action. A fresh exact unique clickable node is required.
    private fun scopedTap(arguments: JsonObject, service: FdsAccessibilityService,
                          root: AccessibilityNodeInfo, epoch: Long): JsonObject {
        val wanted = scopedText(arguments) ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS,
            "受限角色只支持唯一可见文字按钮（text），不支持编号或 index。")
        val window = BridgeForeground.stamp(root, epoch)
        fun authorized() = scopedPackage(service, window.pkg) &&
            ScopedResourceContext.allowsScreen(window.pkg) && BridgeForeground.current(service, window)
        fun fail(): Nothing = throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED,
            "无法验证当前窗口和唯一操作节点；未尝试其他点击方式。")
        fun sameNodeWindow(n: AccessibilityNodeInfo) = n.packageName?.toString() == window.pkg &&
            n.windowId == window.windowId
        fun labelMatches(n: AccessibilityNodeInfo) =
            n.text?.toString()?.trim() == wanted || n.contentDescription?.toString()?.trim() == wanted
        if (!authorized()) fail()
        var budget = 500
        val matches = mutableListOf<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (--budget < 0 || depth > 40 || BridgeForeground.generation() != epoch) fail()
            if (!sameNodeWindow(n) || n.isPassword) return
            if (n.isVisibleToUser && labelMatches(n)) {
                matches.add(n)
                if (matches.size > 20) fail()
            }
            for (i in 0 until n.childCount) walk(n.getChild(i) ?: fail(), depth + 1)
        }
        walk(root, 0)
        // 按钮的文字常常写在里层，能点的是外面那一层
        val (label, node) = singleTarget(matches, { it.parent }) { it.isClickable && it.isVisibleToUser && sameNodeWindow(it) } ?: fail()
        if (!label.refresh() || !label.isVisibleToUser || !node.refresh() || !sameNodeWindow(node) || !node.isVisibleToUser ||
            !node.isEnabled || !node.isClickable || node.isPassword || !labelMatches(label) || !authorized()) fail()
        if (!node.guardedAction(AccessibilityNodeInfo.ACTION_CLICK))
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "节点未确认接受点击；不会自动重试。")
        return buildJsonObject {
            put("tapped", true)
            put("method", "scoped_node")
            put("package", window.pkg)
            put("verified", false)
        }
    }

    internal companion object {
        /** 这些文字按下去会落到哪个控件：自己能点就是自己，否则往外最多找四层。点了没反应的文字不算；落到不同控件时分不清，返回空。 */
        internal fun <N> singleTarget(labels: List<N>, up: (N) -> N?, clickable: (N) -> Boolean): Pair<N, N>? {
            val hits = labels.mapNotNull { l ->
                var n: N? = l; var left = 4
                while (n != null && !clickable(n)) n = if (left-- > 0) up(n) else null
                n?.let { l to it }
            }
            return if (hits.map { it.second }.distinct().size == 1) hits.first() else null
        }

        internal fun scopedText(arguments: JsonObject): String? {
            if (arguments.keys != setOf("text")) return null
            return (arguments["text"] as? JsonPrimitive)?.takeIf { it.isString }
                ?.content?.trim()?.takeIf { it.length in 1..100 }
        }

        internal fun scopedPackage(service: FdsAccessibilityService, pkg: String): Boolean =
            pkg.isNotBlank() && pkg != "android" && pkg != "com.android.systemui" &&
                pkg != "app.fds" && !pkg.startsWith("app.fds.") &&
                !pkg.contains("inputmethod", ignoreCase = true) &&
                !pkg.contains("launcher", ignoreCase = true) &&
                pkg !in setOf("com.android.settings", "com.hihonor.android.settings", "com.huawei.android.settings") &&
                !ScreenPrivacy.isProtected(pkg) && !app.fds.AppLaunch.isSystemHome(service, pkg)

        internal fun captureScopedWindow(arguments: JsonObject): BridgeForeground.WindowStamp? = try {
            if (scopedText(arguments) == null) null else {
                val service = FdsAccessibilityService.instance
                val epoch = BridgeForeground.generation()
                val root = service?.rootInActiveWindow
                if (service == null || root == null) null else {
                    val stamp = BridgeForeground.stamp(root, epoch)
                    stamp.takeIf { scopedPackage(service, it.pkg) && BridgeForeground.current(service, it) }
                }
            }
        } catch (_: Exception) { null }
    }

    private fun describeNode(node: AccessibilityNodeInfo): String {
        val own = (node.text ?: node.contentDescription)?.toString()?.trim().orEmpty()
        val name = if (own.isNotEmpty()) own else "无文字的控件"
        val cls = node.className?.toString() ?: ""
        val kind = when {
            cls.contains("Switch") || cls.contains("Toggle") -> "开关"
            cls.contains("CheckBox") -> "复选框"
            cls.contains("Button") -> "按钮"
            cls.contains("ImageView") -> "图标"
            else -> "控件"
        }
        return "「" + name.take(30) + "」（" + kind + "）"
    }

    /** 系统的按文字搜有时搜不到（文字在 contentDescription 里等）：自己把整棵树走一遍找。 */
    private fun findByLabel(root: AccessibilityNodeInfo, text: String): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 30 || out.size >= 10) return
            val own = (n.text ?: n.contentDescription)?.toString().orEmpty()
            if (n.isVisibleToUser && !n.isPassword && (own.contains(text, ignoreCase = true) ||
                    (own.isEmpty() && n.isClickable && deepText(n).contains(text, ignoreCase = true)))) out.add(n)
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        // 自己就带这段字的优先，其次挑最小的那个（别点中整个大容器）
        return out.sortedWith(compareBy<AccessibilityNodeInfo>({ if ((it.text ?: it.contentDescription).isNullOrEmpty()) 1 else 0 },
            { val r = Rect(); it.getBoundsInScreen(r); r.width().toLong() * r.height().toLong() }))
    }

    /** 控件和它里面几层子控件的文字拼起来（和 screen.read 给 AI 看的名字一致：「A / B」）。 */
    private fun deepText(node: AccessibilityNodeInfo): String {
        val parts = ArrayList<String>()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 4 || parts.size >= 6) return
            (n.text ?: n.contentDescription)?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(node, 0)
        return parts.joinToString(" / ")
    }

    /** 页面上最大的可滚动区域（主列表），而不是最先碰到的那个（常常是顶部标题栏或横向小条）。 */
    private fun largestScrollable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0L
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (depth > 25) return
            if (n.isScrollable && n.isVisibleToUser) {
                val r = Rect(); n.getBoundsInScreen(r)
                val area = r.width().toLong() * r.height().toLong()
                if (area > bestArea) { bestArea = area; best = n }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        return best
    }

    private fun clickableSelfOrParent(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var steps = 0
        while (current != null && steps < 8) {
            if (current.isClickable && current.isEnabled) return current
            current = current.parent
            steps++
        }
        return null
    }

    private fun textOf(arguments: JsonObject): String =
        (arguments["text"] as? JsonPrimitive)?.contentOrNull ?: ""

    private fun indexOf(arguments: JsonObject): Int =
        (arguments["index"] as? JsonPrimitive)?.intOrNull ?: 0

    private fun elementOf(arguments: JsonObject): Int? =
        (arguments["element"] as? JsonPrimitive)?.intOrNull
}
