package app.fds.tools.screen

import android.graphics.Rect
import android.os.Build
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
import kotlinx.serialization.json.put

/**
 * screen.elements: lists what is on screen as numbered elements with a position, a label and a type.
 * Labels come from the accessibility tree; when the user allowed screenshots, text read from the picture
 * (on the phone, nothing is uploaded) fills in icons without a label and adds text the tree does not have.
 * Read-only. Refuses protected apps. Long digit strings are masked.
 */
class ScreenElementsTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "screen.elements",
        version = 1,
        name = "识别屏幕元素",
        description = "把当前屏幕整理成带编号的元素列表：n、label（名字）、type（button/input/switch/image/text…）、" +
            "x,y（中心）、box（范围）、source（node=来自界面结构，ocr=来自截图文字）。" +
            "比 screen.read 更适合游戏和自绘界面。要点击就用 screen.tap_point 的 n。点完后重新调用确认结果。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM,
        requiredCapabilities = setOf(Capability.ACCESSIBILITY_SERVICE),
        approval = ApprovalMode.NEVER,
        timeoutMs = 25_000,
        readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "识别屏幕上的元素"

    /** 识别要一两秒，期间有任何窗口动静就得重来；只读，自己重试，不让 AI 白跑一趟。 */
    override fun execute(arguments: JsonObject): JsonObject = app.fds.ScreenNotice.aside { readSettled() }

    private fun readSettled(): JsonObject {
        val end = android.os.SystemClock.elapsedRealtime() + 12_000
        while (true) {
            try { return readOnce() } catch (e: Moved) {
                if (android.os.SystemClock.elapsedRealtime() > end) throw ToolException(ErrorCodes.EXECUTION_FAILED,
                    "识别期间窗口一直在变化（来自" + e.from + "），没有读成。稍等再试，或改用 screen.read。")
                Thread.sleep(300)
            }
        }
    }
    private class Moved(val from: String) : Exception()

    private fun readOnce(): JsonObject {
        val service = FdsAccessibilityService.instance
            ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "accessibility service is not running")
        val epoch = app.fds.BridgeForeground.generation()
        val root = service.rootInActiveWindow
            ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "no screen content available yet")
        val pkg = root.packageName?.toString() ?: ""
        val notificationFrame = app.fds.core.cage.NotificationFrame.begin(service, pkg)
        val window = app.fds.BridgeForeground.stamp(root, epoch)
        val scoped = app.fds.core.execution.ScopedResourceContext.active()
        if ((scoped && !app.fds.core.execution.ScopedResourceContext.allowsScreen(pkg)) ||
            !ScreenPrivacy.requestReadIfNeeded(pkg)) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "this app's screen is protected and cannot be read")
        }
        if (!app.fds.BridgeForeground.current(service, window) || ScreenPrivacy.isReadProtected(pkg))
            throw moved(service, pkg)
        val nodes = ArrayList<Element>()
        walk(root, 0, nodes)

        val ocrAllowed = service.getSharedPreferences("fds_prefs", android.content.Context.MODE_PRIVATE).getBoolean("allow_ocr", false)
        var ocrNote = ""
        var shot: android.graphics.Bitmap? = null
        val ocr = ArrayList<Pair<Box, String>>()
        if (!scoped && ocrAllowed && Build.VERSION.SDK_INT >= 30) {
            if (!app.fds.BridgeForeground.current(service, window) || ScreenPrivacy.isReadProtected(pkg))
                throw moved(service, pkg)
            val bitmap = ScreenOcr.capture(service)
            if (bitmap == null) {
                ocrNote = "截图失败（code " + ScreenOcr.lastError.get() + "），只用了界面结构"
            } else {
                val text = ScreenOcr.recognize(bitmap)
                shot = bitmap
                if (text == null) ocrNote = "文字识别失败，只用了界面结构"
                else for (block in text.textBlocks) for (line in block.lines) {
                    val b = line.boundingBox ?: continue
                    val clean = line.text.trim().replace(Regex("\\d{6,}"), "******")
                    if (clean.isNotEmpty()) ocr.add(Box(b.left, b.top, b.right, b.bottom) to clean)
                }
            }
        } else {
            ocrNote = if (scoped) "白名单读屏仅返回本应用界面结构" else "没有开启“截图识别”，只用了界面结构（图标可能没有名字）"
        }

        if (!app.fds.BridgeForeground.current(service, window) || ScreenPrivacy.isReadProtected(pkg)) {
            shot?.recycle()
            throw moved(service, pkg)
        }
        var merged = ElementMerge.merge(nodes, ocr)
        // Icons with no name: look them up in the local label library (nothing leaves the phone).
        val hashes = HashMap<Int, IconKey>()
        var libHits = 0
        val bmp = shot
        if (bmp != null) {
            val store = IconLabels.get(service)
            merged = merged.mapIndexed { i, e ->
                if (e.label != ElementMerge.NO_LABEL || e.source != "node") return@mapIndexed e
                val key = IconLabels.fingerprint(bmp, e.box) ?: return@mapIndexed e
                hashes[i] = key
                val hit = store.find(pkg, key.hash, key.w, key.h)
                if (hit != null) {
                    store.hit(pkg, hit)
                    libHits++
                    e.copy(label = hit.label, source = "lib")
                } else e
            }
            bmp.recycle()
        }
        if (!app.fds.BridgeForeground.current(service, window) || ScreenPrivacy.isReadProtected(pkg))
            throw moved(service, pkg)
        if (scoped && !app.fds.core.execution.ScopedResourceContext.allowsScreen(pkg))
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "screen authorization expired or revoked")
        if (!scoped) IconLabels.last = IconLabels.Last(pkg, hashes)
        // screen.tap_point(n) taps the centre of the numbered element.
        if (!scoped) ScreenOcr.lastItems = merged.map { OcrItem(it.label, it.box.cx, it.box.cy) }
        val metrics = app.fds.side.SideScreen.metrics(service)
        return notificationFrame.result(screenshot = shot != null) {
            put("package", pkg)
            if (!scoped) {
                put("window_id", window.windowId)
                put("foreground_evidence", "accessibility_window_observation")
                put("instance_verified", false)
            }
            put("screen_width", metrics.widthPixels)
            put("screen_height", metrics.heightPixels)
            put("count", merged.size)
            put("elements", buildJsonArray {
                for ((i, e) in merged.withIndex()) {
                    add(buildJsonObject {
                        put("n", i)
                        put("label", e.label)
                        put("type", e.type)
                        put("x", e.box.cx)
                        put("y", e.box.cy)
                        put("box", "${e.box.l},${e.box.t},${e.box.r},${e.box.b}")
                        put("source", e.source)
                    })
                }
            })
            if (ocrNote.isNotEmpty()) put("note", ocrNote)
            val unnamed = merged.withIndex().filter { it.value.label == ElementMerge.NO_LABEL && hashes.containsKey(it.index) }.map { it.index }
            if (unnamed.isNotEmpty()) {
                put("unnamed_icons", buildJsonArray { for (i in unnamed.take(20)) add(JsonPrimitive(i)) })
                put("hint", "这些编号的图标没有名字。点过之后如果弄清了它是什么（例如点了进入设置页），用 screen_label_icon 给它起名，下次同一个应用里就能直接认出。")
            }
        }
    }

    /** 只有窗口动了才值得重读；权限变了就照实说。 */
    private fun moved(service: FdsAccessibilityService, pkg: String): Exception = if (ScreenPrivacy.isReadProtected(pkg))
        ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "识别期间权限已变化，没有读取。")
        else Moved(app.fds.BridgeForeground.why(service.packageName, pkg))

    private fun walk(node: AccessibilityNodeInfo, depth: Int, out: MutableList<Element>) {
        if (depth > 40 || out.size >= 400) return
        val scoped = app.fds.core.execution.ScopedResourceContext.active()
        if (scoped && (node.isPassword || !app.fds.core.execution.ScopedResourceContext.allowsScreen(node.packageName?.toString().orEmpty()))) return
        if (node.isVisibleToUser && !node.isPassword) {
            val r = Rect()
            node.getBoundsInScreen(r)
            val own = (node.text ?: node.contentDescription)?.toString()?.trim().orEmpty()
            val interactive = node.isClickable || node.isCheckable || node.isEditable
            if (r.width() > 0 && r.height() > 0 && (interactive || own.isNotEmpty())) {
                val label = when {
                    own.isNotEmpty() -> own.take(40)
                    scoped -> ElementMerge.NO_LABEL
                    else -> childText(node).ifEmpty { ElementMerge.NO_LABEL }
                }
                // Plain text inside a labelled control is the control's own label, not a separate thing.
                val covered = !interactive && out.any { it.type != "text" && it.label.contains(label) && it.box.contains(r.centerX(), r.centerY()) }
                if (!covered) out.add(Element(Box(r.left, r.top, r.right, r.bottom), label, typeOf(node, interactive), "node"))
            }
        }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            walk(c, depth + 1, out)
        }
    }

    private fun childText(node: AccessibilityNodeInfo): String {
        val found = ArrayList<String>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(node)
        var visited = 0
        while (queue.isNotEmpty() && visited < 20 && found.size < 2) {
            val n = queue.removeFirst()
            visited++
            if (n !== node && n.isVisibleToUser && !n.isPassword) {
                val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
                if (t.isNotEmpty()) found.add(t)
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.addLast(it) }
        }
        return found.joinToString(" / ").take(40)
    }

    private fun typeOf(node: AccessibilityNodeInfo, interactive: Boolean): String {
        val c = node.className?.toString() ?: ""
        return when {
            node.isEditable -> "input"
            c.contains("Switch") || c.contains("Toggle") -> "switch"
            c.contains("CheckBox") -> "checkbox"
            c.contains("RadioButton") -> "radio"
            c.contains("Button") -> "button"
            c.contains("ImageView") -> "image"
            interactive -> "item"
            else -> "text"
        }
    }
}
