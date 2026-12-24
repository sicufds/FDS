package app.fds.tools.device

import app.fds.tools.screen.guardedAction

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.screen.FdsAccessibilityService
import app.fds.tools.screen.ScreenPrivacy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * ai_app.ask：把一句话交给手机上的另一个 AI 应用（豆包、ChatGPT、Claude、DeepSeek……），
 * 等它回答完，把回复文字拿回来。不替用户登录、付款，也不点任何付费入口；遇到就停下来说明卡在哪。
 * task 留空 = 不再发送，只继续等待并读取当前屏幕上的回复（上次没等完时用）。
 */
class AiAppAskTool(private val context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "ai_app.ask",
        version = 1,
        name = "委托其他 AI 应用",
        description = "把任务发给手机上的另一个 AI 应用并取回它的文字回复：自动打开应用、新建对话、输入、点发送、等它回答完。" +
            "package 用 device.list_apps 查准确包名；task 是要发给它的完整说明（它看不到你的上下文，要写清楚）。" +
            "生图、生视频也是这样发文字让它做，做完用 screen.read 看结果、再用文件工具找成品。" +
            "task 留空表示不再发送，只继续等待并读取当前回复（上次 finished=false 时用）。" +
            "遇到登录、付费、验证码会停下并告诉你卡在哪，不要替用户处理。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("package", buildJsonObject { put("type", "string"); put("maxLength", 255) })
                put("task", buildJsonObject { put("type", "string"); put("maxLength", 3000) })
                put("new_chat", buildJsonObject { put("type", "boolean") })
                put("max_wait", buildJsonObject { put("type", "integer") })
            })
            put("required", buildJsonArray { add("package") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.MEDIUM,
        requiredCapabilities = setOf(
            Capability.LAUNCH_APPS, Capability.ACCESSIBILITY_SERVICE,
            Capability.ACCESSIBILITY_INPUT, Capability.ACCESSIBILITY_TOUCH
        ),
        approval = ApprovalMode.ALWAYS,
        timeoutMs = 190_000,
        readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String {
        val pkg = str(arguments, "package")
        val label = appLabel(pkg)
        val task = str(arguments, "task")
        return if (task.isBlank()) "继续等待「$label」回答并读取回复"
        else "把这段话发给「$label」并取回它的回复：" + task.replace("\n", " ").take(80)
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val pkg = str(arguments, "package")
        val task = str(arguments, "task").trim()
        val newChat = (arguments["new_chat"] as? JsonPrimitive)?.booleanOrNull ?: true
        val maxWait = ((arguments["max_wait"] as? JsonPrimitive)?.intOrNull ?: 90).coerceIn(10, 170)

        if (ScreenPrivacy.isProtected(pkg)) {
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "the user does not allow the AI to use this app (blacklist / whitelist / money app). Tell the user; do not work around it.")
        }
        val service = FdsAccessibilityService.instance
            ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "accessibility service is not running")

        if (task.isNotEmpty()) {
            app.fds.CageRuntime.caller()?.let { app.fds.OnBehalf.touching(context, it.subject, setOf(pkg), true) }
            val opened = OpenAppTool(appContext).execute(buildJsonObject { put("package", pkg) })
            if ((opened["needs_choice"] as? JsonPrimitive)?.booleanOrNull == true) {
                throw ToolException(ErrorCodes.EXECUTION_FAILED, "a choice window popped up (原版/分身). Use device.open_app and the tap tools to choose, then call ai_app.ask again.")
            }
        }
        waitForeground(service, pkg)

        if (task.isEmpty()) {
            return waitAndRead(service, pkg, lastTask, emptyList(), maxWait, "continued")
        }

        // 1. 新对话（找不到就算了，很多应用打开就是新对话）
        if (newChat) {
            val root = rootOf(service, pkg)
            val nodes = walk(root)
            val btn = nodes.firstOrNull { it.isVisibleToUser && label(it) in NEW_CHAT }
            if (btn != null) {
                click(btn)
                sleep(1800)
            }
        }

        // 2. 输入（普通输入框直接填；自绘输入框靠真实点击聚焦、粘贴）
        var root = rootOf(service, pkg)
        var nodes = walk(root)
        val before = visibleTexts(nodes)
        val input = findInput(service, pkg, nodes)
            ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "no input box found in this app. " + dump(nodes))
        val key = task.take(12)
        typeInto(service, input, task)
        sleep(800)

        // 3. 发送
        root = rootOf(service, pkg)
        nodes = walk(root)
        val typed = visibleTexts(nodes).any { it.contains(key) } ||
            nodes.any { it.isVisibleToUser && it.isEditable && (it.text?.toString() ?: "").contains(key) } ||
            nodes.any { it.isVisibleToUser && label(it) in SEND_WORDS }
        val method = pressSend(nodes, input.node, typed || input.editable)
        clearClip()
        if (method == null) {
            throw ToolException(
                ErrorCodes.TARGET_NOT_FOUND,
                (if (typed) "text was typed but no send button was found. " else "could not get the text into the input box (paste/typing not accepted). ") +
                    "Look with screen.read and finish by hand if you can, or tell the user. " + dump(nodes)
            )
        }
        lastTask = task
        sleep(2500)
        return waitAndRead(service, pkg, task, before, maxWait, method)
    }

    private fun waitAndRead(
        service: FdsAccessibilityService, pkg: String, task: String,
        before: List<String>, maxWait: Int, method: String
    ): JsonObject {
        val deadline = System.currentTimeMillis() + maxWait * 1000L
        var lastSig = ""
        var stable = 0
        var reply = emptyList<String>()
        var all = emptyList<String>()
        var finished = false
        var needUser: String? = null
        while (System.currentTimeMillis() < deadline) {
            val root = rootOf(service, pkg)
            all = visibleTexts(walk(root))
            reply = AiAppReply.extract(before, all, task)
            val generating = AiAppReply.isGenerating(all)
            val sig = reply.joinToString("\n")
            if (!generating && sig.isNotEmpty() && sig == lastSig) stable++ else stable = 0
            lastSig = sig
            if (stable >= 3) { finished = true; break }
            if (sig.isEmpty()) {
                needUser = AiAppReply.needsUser(all)
                if (needUser != null) break
            }
            sleep(2000)
        }
        val text = reply.joinToString("\n")
        return buildJsonObject {
            put("package", pkg)
            put("send_method", method)
            put("finished", finished)
            put("reply", text.take(MAX_REPLY))
            if (text.length > MAX_REPLY) put("note", "reply was cut at $MAX_REPLY chars")
            if (needUser != null) put("needs_user", "the app shows 「$needUser」: the user has to log in / pay / verify by themselves. Stop and tell the user.")
            else if (!finished) put("note", "not finished within ${maxWait}s (or the reply is long and scrolled). Call ai_app.ask again with task empty to keep waiting, or screen.scroll + screen.read to see the rest.")
            else if (text.isEmpty()) put("note", "finished but no reply text could be read; use screen.read to look.")
        }
    }

    /** 点发送；返回用的办法，找不到返回 null。 */
    private fun pressSend(nodes: List<AccessibilityNodeInfo>, input: AccessibilityNodeInfo, allowGuess: Boolean): String? {
        val labeled = nodes.lastOrNull { it.isVisibleToUser && label(it) in SEND_WORDS && clickTarget(it) != null }
        if (labeled != null) { click(labeled); return "label" }

        if (!allowGuess) return null
        val ib = Rect(); input.getBoundsInScreen(ib)
        val guess = nodes.filter { n ->
            if (!n.isVisibleToUser || !n.isClickable || n.isEditable) return@filter false
            val lb = label(n).lowercase()
            if (NOT_SEND.any { lb.contains(it) }) return@filter false
            val b = Rect(); n.getBoundsInScreen(b)
            val cy = b.centerY()
            cy in (ib.top - 20)..(ib.bottom + 20) && b.centerX() >= ib.right - ib.width() / 4 && b.width() < ib.width()
        }.maxByOrNull { val b = Rect(); it.getBoundsInScreen(b); b.centerX() }
        if (guess != null && guess.guardedAction(AccessibilityNodeInfo.ACTION_CLICK)) return "guessed_button"

        if (Build.VERSION.SDK_INT >= 30 && input.isEditable &&
            input.guardedAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) return "ime_enter"
        return null
    }


    private class Input(val node: AccessibilityNodeInfo, val editable: Boolean)

    private fun findInput(service: FdsAccessibilityService, pkg: String, nodes: List<AccessibilityNodeInfo>): Input? {
        nodes.firstOrNull { it.isVisibleToUser && it.isEditable && !it.isPassword }?.let { return Input(it, true) }
        // 输入框有时在同一应用的另一个窗口里
        try {
            for (w in service.windows) {
                val r = w.root ?: continue
                if (r.packageName?.toString() != pkg) continue
                walk(r).firstOrNull { it.isVisibleToUser && it.isEditable && !it.isPassword }?.let { return Input(it, true) }
            }
        } catch (e: Exception) {
        }
        nodes.firstOrNull { it.isVisibleToUser && (it.className?.toString() ?: "").contains("EditText") }?.let { return Input(it, true) }
        // 自绘输入框：认“发消息…”这类提示文字
        val hint = nodes.firstOrNull { n ->
            val t = label(n)
            n.isVisibleToUser && t.length in 2..30 && HINTS.any { t.contains(it, ignoreCase = true) } &&
                (n.isClickable || n.isFocusable || clickTarget(n) != null)
        }
        return hint?.let { Input(it, false) }
    }

    private fun typeInto(service: FdsAccessibilityService, input: Input, task: String) {
        val node = input.node
        if (input.editable) {
            if (!node.isFocused) {
                if (!node.guardedAction(AccessibilityNodeInfo.ACTION_FOCUS)) node.guardedAction(AccessibilityNodeInfo.ACTION_CLICK)
                sleep(300)
            }
            if (setText(node, task)) return
        }
        // 真实点击让它获得焦点
        val b = Rect(); node.getBoundsInScreen(b)
        service.humanTap(b)
        sleep(900)
        val focused = service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable && setText(focused, task)) return
        // 剪贴板 + 粘贴
        try {
            val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("fds", task))
        } catch (e: Exception) {
        }
        val target = focused ?: node
        if (target.guardedAction(AccessibilityNodeInfo.ACTION_PASTE)) {
            sleep(600)
            return
        }
        // 长按输入框，点弹出的“粘贴”
        service.tapAt(b.centerX(), b.centerY(), 800)
        sleep(900)
        val r2 = service.rootInActiveWindow
        if (r2 != null) {
            val paste = walk(r2).firstOrNull { it.isVisibleToUser && label(it) in PASTE_WORDS }
            if (paste != null) {
                click(paste)
                sleep(600)
            }
        }
    }

    private fun setText(node: AccessibilityNodeInfo, task: String): Boolean {
        val args = Bundle()
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, task)
        return node.guardedAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun clearClip() {
        try {
            val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("", ""))
        } catch (e: Exception) {
        }
    }

    /** 失败时把屏幕结构写进错误信息，方便从日志里看出它到底是什么控件。 */
    private fun dump(nodes: List<AccessibilityNodeInfo>): String {
        val items = nodes.filter { it.isVisibleToUser }.take(45).map { n ->
            val b = Rect(); n.getBoundsInScreen(b)
            val cls = (n.className?.toString() ?: "").substringAfterLast('.')
            cls + "[" + label(n).take(14) + "]" +
                (if (n.isEditable) "E" else "") + (if (n.isClickable) "C" else "") + (if (n.isFocusable) "F" else "") +
                "@" + b.centerX() + "," + b.centerY()
        }
        return "UI dump: " + items.joinToString(" ; ")
    }

    private fun rootOf(service: FdsAccessibilityService, pkg: String): AccessibilityNodeInfo {
        val root = service.rootInActiveWindow
            ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "no screen content available")
        val now = root.packageName?.toString() ?: ""
        if (now != pkg) {
            if (ScreenPrivacy.isProtected(now)) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "left the app for a protected one, stopped")
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "the screen is no longer the target app (now $now). Something interrupted; look with screen.read.")
        }
        return root
    }

    private fun waitForeground(service: FdsAccessibilityService, pkg: String) {
        var waited = 0
        while (waited < 10_000) {
            val now = service.rootInActiveWindow?.packageName?.toString()
            if (now == pkg) { sleep(1200); return }
            sleep(500); waited += 500
        }
        throw ToolException(ErrorCodes.EXECUTION_FAILED, "the app did not come to the foreground (Android may block background launches, or it needs the user to unlock)")
    }

    private fun walk(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun rec(n: AccessibilityNodeInfo, d: Int) {
            if (d > 40 || out.size >= 1500) return
            out.add(n)
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                rec(c, d + 1)
            }
        }
        rec(root, 0)
        return out
    }

    private fun label(n: AccessibilityNodeInfo): String =
        (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()

    private fun visibleTexts(nodes: List<AccessibilityNodeInfo>): List<String> {
        val out = ArrayList<String>()
        for (n in nodes) {
            if (!n.isVisibleToUser || n.isEditable || n.isPassword) continue
            val t = label(n)
            if (t.isEmpty()) continue
            if (out.isNotEmpty() && out.last() == t) continue
            out.add(t)
        }
        return out
    }

    private fun clickTarget(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var c: AccessibilityNodeInfo? = n
        var i = 0
        while (c != null && i < 6) {
            if (c.isClickable) return c
            c = c.parent
            i++
        }
        return null
    }

    private fun click(n: AccessibilityNodeInfo) {
        (clickTarget(n) ?: n).guardedAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private fun stuckHint(nodes: List<AccessibilityNodeInfo>): String {
        val t = visibleTexts(nodes).take(12).joinToString(" | ")
        return "screen shows: $t"
    }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "stopped")
        }
    }

    private fun appLabel(pkg: String): String = try {
        val pm = appContext.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    private fun str(a: JsonObject, k: String): String = (a[k] as? JsonPrimitive)?.contentOrNull ?: ""

    companion object {
        private const val MAX_REPLY = 6000
        @Volatile private var lastTask: String = ""
        private val NEW_CHAT = setOf("新对话", "新建对话", "新聊天", "新建聊天", "开启新对话", "开始新对话", "New chat", "new chat", "New Chat")
        private val SEND_WORDS = setOf("发送", "发送消息", "Send", "send", "Send message", "send message", "提交")
        private val HINTS = listOf("发消息", "输入", "说点什么", "问点什么", "Message", "Ask", "Type a", "给 ", "问我")
        private val PASTE_WORDS = setOf("粘贴", "Paste", "貼上")
        private val NOT_SEND = listOf("上传", "文件", "搜索", "search", "upload", "语音", "录音", "麦克风", "mic", "voice", "附件", "相机", "拍照", "更多", "加号", "添加", "attach", "camera", "plus", "more", "+", "表情", "深度思考", "联网")
    }
}
