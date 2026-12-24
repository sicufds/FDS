package app.fds.tools.device

import app.fds.tools.screen.guardedGlobalAction

import app.fds.tools.screen.guardedAction

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import app.fds.ChatInbox
import app.fds.OwnAccounts
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.Capability
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import app.fds.tools.screen.FdsAccessibilityService
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

private fun props(vararg p: Pair<String, Int>): JsonObject = buildJsonObject {
    put("type", "object")
    put("properties", buildJsonObject { for ((k, max) in p) put(k, buildJsonObject { put("type", "string"); put("maxLength", max) }) })
    put("additionalProperties", false)
}

private fun withRequired(o: JsonObject, vararg r: String): JsonObject = JsonObject(o + ("required" to JsonArray(r.map { JsonPrimitive(it) })))

/** social.inbox：看 AI 自己的 QQ 收到的消息（从通知栏来的，不碰屏幕）。 */
class SocialInboxTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "social.inbox", version = 1, name = "QQ 消息",
        description = "看你自己的 QQ 号收到的消息（从通知栏拿到的，不用打开 QQ）。不给 chat：列出未读和最近的聊天；给 chat（好友名或群名）：看这个聊天最近的来往。" +
            "只有来过通知的消息才有，更早的聊天记录要打开 QQ 看。回复用 social.reply。",
        inputSchema = props("chat" to 60),
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(), approval = ApprovalMode.NEVER, timeoutMs = 5_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject) = if (arguments.s("chat").isEmpty()) "看 QQ 消息" else "看 QQ 聊天：" + arguments.s("chat")

    override fun execute(arguments: JsonObject): JsonObject {
        val p = appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        if (FdsNotificationListener.instance == null) throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE,
            "没有通知使用权：请用户到 FDS「我的 → 右上角齿轮「设置」」里打开“读取通知”")
        val list = ChatInbox.all(p)
        val now = System.currentTimeMillis()
        val q = arguments.s("chat")
        if (q.isEmpty()) {
            val unread = list.filter { !it.seen && it.sender != ChatInbox.ME }
            val chats = list.map { it.chat }.distinct().reversed().take(10)
            ChatInbox.markSeen(p)
            return buildJsonObject {
                put("unread", buildJsonArray { for (m in unread.takeLast(30)) add(ChatInbox.line(m, now)) })
                put("recent_chats", buildJsonArray { for (c in chats) add(c) })
                if (list.isEmpty()) put("note", "还没收到过消息。QQ 里的“通知显示消息详情”要开着，这里才看得到内容。")
            }
        }
        val hit = ChatInbox.find(list, q) ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这个聊天。最近的聊天：" + list.map { it.chat }.distinct().takeLast(8).joinToString("、"))
        val talk = list.filter { it.chatKey == hit.chatKey }.takeLast(20)
        ChatInbox.markSeen(p, hit.chatKey)
        return buildJsonObject {
            put("chat", hit.chat)
            put("messages", buildJsonArray { for (m in talk) add(ChatInbox.line(m, now)) })
        }
    }
}

/**
 * social.reply：用 AI 自己的 QQ 号回一条消息。不用 AI 一步步看屏幕：
 * 点通知直达那个聊天 → 确认标题是对的人 → 把字填进输入框 → 点“发送”→ 看一眼发出去了 → 回到原来的界面。
 * 只用在 AI 自己的账号上；用户的账号一律拒绝。
 */
class SocialReplyTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "social.reply", version = 1, name = "回 QQ 消息",
        description = "用你自己的 QQ 号回一条消息：chat=好友名或群名（social.inbox 里的），text=要发的话。" +
            "它会直接打开那个聊天、填好、发出去、再确认，一两秒就好，不要自己打开 QQ 去翻找。一次一条，像人聊天一样别太长。",
        inputSchema = withRequired(props("chat" to 60, "text" to 500), "chat", "text"),
        risk = RiskLevel.MEDIUM, requiredCapabilities = setOf(Capability.ACCESSIBILITY_INPUT), approval = ApprovalMode.NEVER,
        timeoutMs = 25_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject) = "回 QQ（" + arguments.s("chat") + "）：" + arguments.s("text").take(30)

    override fun execute(arguments: JsonObject): JsonObject {
        val p = appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val text = arguments.s("text")
        if (text.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "text 不能为空")
        val to = ChatInbox.find(ChatInbox.all(p), arguments.s("chat"))
            ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "收件箱里没有这个聊天（只能回最近来过消息的）。先用 social.inbox 看有哪些。")
        if (!ChatInbox.aiAccount(p, to.pkg, to.twin)) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "这是用户的 QQ 号，不能替他发；要发就把写好的话给用户。")
        if (OwnAccounts.left(p) <= 0) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "今天的互动次数用完了")
        val service = FdsAccessibilityService.instance ?: throw ToolException(ErrorCodes.CAPABILITY_UNAVAILABLE, "读屏幕（无障碍）没开")
        val before = app.fds.ForegroundApp.last

        // 1. 直达聊天窗口：优先用通知自己的“点击”，没有就打开 QQ 在消息列表里点这个名字
        var how = "通知直达"
        val pi = ChatInbox.intentFor(to.chatKey)
        val sentIntent = pi != null && try {
            val opts = if (android.os.Build.VERSION.SDK_INT >= 34) android.app.ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle() else null
            pi.send(appContext, 0, null, null, null, null, opts); true
        } catch (e: Exception) { false }
        var root = if (sentIntent) ChatSend.waitApp(service, to.pkg, 5000) else null
        if (root == null) {
            how = "打开 QQ 找到这个聊天"
            if (!app.fds.AppLaunch.launch(appContext, to.pkg, to.twin)) throw ToolException(ErrorCodes.EXECUTION_FAILED, "打不开 QQ")
            app.fds.SocialAccounts.noteLaunch(to.pkg, to.twin)
            root = ChatSend.waitApp(service, to.pkg, 6000) ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "QQ 没打开（可能弹了选择窗口），可以用 device.open_app 自己打开再试")
            if (ChatSend.findInput(root) == null) {
                val item = ChatSend.findText(root, to.chat) ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND,
                    "消息列表里没找到「" + to.chat + "」，可以用屏幕工具自己找")
                ChatSend.clickable(item)?.guardedAction(AccessibilityNodeInfo.ACTION_CLICK)
                Thread.sleep(1200)
                root = service.rootInActiveWindow ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "聊天窗口没打开")
            }
        }

        // 2. 确认是对的聊天（标题里有这个名字），不对就不发
        if (!ChatSend.titleMatches(ChatSend.texts(root), to.chat)) {
            Thread.sleep(800)
            root = service.rootInActiveWindow ?: root
            if (!ChatSend.titleMatches(ChatSend.texts(root), to.chat)) {
                ChatSend.goBack(appContext, service, before, false)
                throw ToolException(ErrorCodes.EXECUTION_FAILED, "打开的不是「" + to.chat + "」的聊天，没发。可以用屏幕工具自己进去再回。")
            }
        }

        // 3. 填字
        val input = ChatSend.findInput(root) ?: run {
            ChatSend.goBack(appContext, service, before, false)
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "聊天里没找到输入框（可能被禁言或不是聊天页）")
        }
        if (!input.isFocused) input.guardedAction(AccessibilityNodeInfo.ACTION_FOCUS) || input.guardedAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!input.guardedAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            ChatSend.goBack(appContext, service, before, false)
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "QQ 不让直接填字")
        }
        OwnAccounts.noteTyped(to.pkg, text)
        try { app.fds.SocialGuard.noteTyped(to.pkg) } catch (e: Throwable) { }
        Thread.sleep(400)

        // 4. 点“发送”（先记一笔互动；档案里不让回就把字清掉）
        val now2 = service.rootInActiveWindow ?: root
        val send = ChatSend.findText(now2, "发送", exact = true)?.let { ChatSend.clickable(it) }
        if (send == null) {
            input.guardedAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "") })
            ChatSend.goBack(appContext, service, before, false)
            throw ToolException(ErrorCodes.EXECUTION_FAILED, "没找到“发送”按钮，没发")
        }
        if (!OwnAccounts.use(p, to.pkg, "点击「发送」")) {
            input.guardedAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "") })
            ChatSend.goBack(appContext, service, before, false)
            throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "今天的互动次数用完了，或者档案里没允许回复")
        }
        send.guardedAction(AccessibilityNodeInfo.ACTION_CLICK)
        Thread.sleep(700)

        // 5. 确认：输入框空了，或者聊天里出现了这句话
        input.refresh()
        val left = input.text?.toString().orEmpty()
        val shown = ChatSend.texts(service.rootInActiveWindow ?: now2).any { it.contains(text.take(12)) }
        val ok = !left.contains(text.take(12)) || shown && left.isEmpty()
        if (ok) ChatInbox.noteSent(p, to, text)
        ChatInbox.markSeen(p, to.chatKey)
        ChatSend.goBack(appContext, service, before, false)
        return buildJsonObject {
            put("sent", ok)
            put("to", to.chat)
            put("how", how)
            if (!ok) put("note", "点了发送，但没确认到发出去了（输入框还有字）。用 screen.read 看一眼再决定，别重复发。")
        }
    }
}

/** social.reply 用的小工具：只用读屏服务的界面树，不截图。 */
object ChatSend {
    fun waitApp(service: FdsAccessibilityService, pkg: String, ms: Long): AccessibilityNodeInfo? {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            val r = service.rootInActiveWindow
            if (r?.packageName?.toString() == pkg) { Thread.sleep(500); return service.rootInActiveWindow ?: r }
            Thread.sleep(200)
        }
        return null
    }

    private fun walk(n: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, depth: Int = 0) {
        if (n == null || depth > 30 || out.size > 400) return
        out.add(n)
        for (i in 0 until n.childCount) walk(n.getChild(i), out, depth + 1)
    }

    fun nodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> = mutableListOf<AccessibilityNodeInfo>().also { walk(root, it) }

    fun texts(root: AccessibilityNodeInfo): List<String> =
        nodes(root).filter { it.isVisibleToUser }.mapNotNull { (it.text ?: it.contentDescription)?.toString()?.trim() }.filter { it.isNotEmpty() }

    /** 纯逻辑：窗口里的字有没有这个聊天的名字（群名后面可能带人数，太长会被截断）。 */
    fun titleMatches(texts: List<String>, chat: String): Boolean {
        val head = chat.trim().take(8)
        if (head.isEmpty()) return false
        return texts.any { t -> t == chat || t.startsWith(head) || (t.length >= 4 && chat.startsWith(t.trimEnd('.', '…'))) }
    }

    /** 聊天输入框：界面上最下面那个能编辑的框。 */
    fun findInput(root: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        nodes(root).filter { it.isEditable && it.isVisibleToUser && !it.isPassword }.maxByOrNull {
            val r = android.graphics.Rect(); it.getBoundsInScreen(r); r.bottom
        }

    fun findText(root: AccessibilityNodeInfo, t: String, exact: Boolean = false): AccessibilityNodeInfo? {
        val all = nodes(root).filter { it.isVisibleToUser }
        fun label(n: AccessibilityNodeInfo) = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
        return all.lastOrNull { label(it) == t } ?: if (exact) null else all.firstOrNull { label(it).startsWith(t.take(8)) && t.isNotBlank() }
    }

    fun clickable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var x: AccessibilityNodeInfo? = n
        repeat(5) {
            val cur = x ?: return null
            if (cur.isClickable && cur.isEnabled) return cur
            x = cur.parent
        }
        return null
    }

    /** 发完回到原来的地方：在出门就留在 QQ；用户是在 FDS 里让它回的，就回 FDS。 */
    fun goBack(c: Context, service: FdsAccessibilityService, before: String, outing: Boolean) {
        if (outing) return
        try {
            if (before == c.packageName) {
                c.packageManager.getLaunchIntentForPackage(c.packageName)?.let {
                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    c.startActivity(it)
                }
            } else service.guardedGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
        } catch (e: Exception) { }
    }
}

/** social.open：在社交/视频应用里直接打开某个视频、帖子、主页（用链接直达，不在应用里翻找）。 */
class SocialOpenTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "social.open", version = 1, name = "直达链接",
        description = "在应用里直接打开一个视频/帖子/主页，省掉在应用里搜索和翻找。url 用网页链接（如 https://www.bilibili.com/video/BV…、https://b23.tv/…）" +
            "或应用自己的链接（如 bilibili://video/BV…）；package 填要用哪个应用打开（如 tv.danmaku.bili）。打开后再用屏幕工具点赞、评论。",
        inputSchema = withRequired(props("url" to 500, "package" to 255), "url"),
        risk = RiskLevel.LOW, requiredCapabilities = setOf(Capability.LAUNCH_APPS), approval = ApprovalMode.NEVER, timeoutMs = 9_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject) = "直达：" + arguments.s("url").take(60)

    override fun execute(arguments: JsonObject): JsonObject {
        val url = arguments.s("url")
        if (!SocialLinks.allowed(url)) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "这种链接不能打开（只支持网页链接和应用自己的链接）")
        val pkg = arguments.s("package").ifEmpty { SocialLinks.guessPackage(url) }
        if (pkg.isNotEmpty() && app.fds.tools.screen.ScreenPrivacy.isProtected(pkg)) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "用户不让 AI 用这个应用")
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (pkg.isNotEmpty() && appContext.packageManager.getLaunchIntentForPackage(pkg) != null) i.setPackage(pkg)
        try { appContext.startActivity(i) } catch (e: Exception) {
            if (i.`package` == null) throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有应用能打开这个链接")
            try { appContext.startActivity(i.setPackage(null)) } catch (x: Exception) { throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有应用能打开这个链接") }
        }
        val service = FdsAccessibilityService.instance
        return buildJsonObject {
            put("opened", true)
            if (pkg.isNotEmpty()) {
                put("package", pkg)
                val choice = try { app.fds.AppLaunch.awaitApp(appContext, pkg) } catch (e: Exception) { null }
                if (choice != null) { put("needs_choice", true); put("window_texts", choice) }
                else if (service != null) app.fds.tools.screen.ScreenChange.glance(service, pkg, this)
            }
        }
    }
}

/** social.post：把写好的动态文字“分享”到应用的发布页（内容已填好），只剩点“发布”。只用在 AI 自己的账号。 */
class SocialPostTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "social.post", version = 1, name = "填好动态",
        description = "要用你自己的账号发动态时用：把 text 分享到 package 那个应用，直接打开它的发布页并填好内容，然后你只要用屏幕工具点“发布”。" +
            "不是每个应用都接受纯文字（小红书通常要图片），打不开就照常在应用里发。只能用在你自己的账号上。",
        inputSchema = withRequired(props("package" to 255, "text" to 2000), "package", "text"),
        risk = RiskLevel.LOW, requiredCapabilities = setOf(Capability.LAUNCH_APPS), approval = ApprovalMode.NEVER, timeoutMs = 9_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject) = "填好动态：" + arguments.s("text").take(30)

    override fun execute(arguments: JsonObject): JsonObject {
        val p = appContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val pkg = arguments.s("package")
        val text = arguments.s("text")
        if (pkg.isEmpty() || text.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "要给 package 和 text")
        if (!(ChatInbox.aiAccount(p, pkg, false) || ChatInbox.aiAccount(p, pkg, true))) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "这个应用里没有你自己的账号；用户的账号请用 share.text 交给用户自己发")
        if (app.fds.tools.screen.ScreenPrivacy.isProtected(pkg)) throw ToolException(ErrorCodes.TARGET_NOT_ALLOWED, "用户不让 AI 用这个应用")
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { appContext.startActivity(i) } catch (e: Exception) {
            throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "这个应用不接受分享文字，照常在应用里发吧")
        }
        OwnAccounts.noteTyped(pkg, text)
        val choice = try { app.fds.AppLaunch.awaitApp(appContext, pkg) } catch (e: Exception) { null }
        val service = FdsAccessibilityService.instance
        return buildJsonObject {
            put("opened", true)
            put("next", "看一眼内容填对没有，再点“发布”；弹出“分享到哪里”就选发动态/发布")
            if (choice != null) { put("needs_choice", true); put("window_texts", choice) }
            else if (service != null) app.fds.tools.screen.ScreenChange.glance(service, pkg, this)
        }
    }
}

/** 链接的小规矩（纯逻辑）。 */
object SocialLinks {
    private val BAD = setOf("intent", "file", "content", "javascript", "data", "tel", "sms", "smsto", "mailto", "market", "alipays", "alipay", "weixin", "upwrdpay")

    fun scheme(url: String): String = Regex("^([a-zA-Z][a-zA-Z0-9+.\\-]*):").find(url.trim())?.groupValues?.get(1)?.lowercase().orEmpty()

    fun allowed(url: String): Boolean {
        val s = scheme(url)
        if (s.isEmpty() || s in BAD) return false
        if ((s == "http" || s == "https") && !Regex("^https?://[^/\\s]+").containsMatchIn(url.trim())) return false
        return url.length <= 500
    }

    fun guessPackage(url: String): String {
        val u = url.lowercase()
        return when {
            u.startsWith("bilibili:") || u.contains("bilibili.com") || u.contains("b23.tv") -> "tv.danmaku.bili"
            u.startsWith("xhsdiscover:") || u.contains("xiaohongshu.com") || u.contains("xhslink.com") -> "com.xingin.xhs"
            u.startsWith("sinaweibo:") || u.contains("weibo.com") || u.contains("weibo.cn") -> "com.sina.weibo"
            u.startsWith("snssdk1128:") || u.contains("douyin.com") -> "com.ss.android.ugc.aweme"
            u.contains("zhihu.com") || u.startsWith("zhihu:") -> "com.zhihu.android"
            u.contains("tieba.baidu.com") -> "com.baidu.tieba"
            else -> ""
        }
    }
}
