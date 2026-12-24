package app.fds.tools.screen

import android.view.accessibility.AccessibilityNodeInfo

/**
 * 1.9.110：弹窗规则层。广告、更新提示、新功能引导这类弹窗，在工具层当场关掉，不花一次 AI 调用。
 *
 * 铁律：
 *  - 只点白名单里的按钮，而且文字要完全一样（「跳过」可以，「跳过并同意」不行）；
 *  - 整个弹窗里只要出现协议、隐私、权限、付款、删除、登录、发送这类字，一律不碰，交给 AI 和用户；
 *  - 不替用户「同意」任何东西，只点「拒绝型」的按钮（跳过、以后再说、关闭…）。
 */
object PopupGuard {
    /** 可以替用户点的按钮（完全匹配）。「取消」不在里面：它也可能取消掉用户正在做的事。 */
    val SAFE = setOf(
        "跳过", "跳过广告", "以后再说", "稍后再说", "下次再说", "暂不", "暂不更新", "暂不需要", "暂不开启",
        "我知道了", "知道了", "不再提醒", "关闭", "下次吧", "以后再试", "不感兴趣"
    )

    /** 弹窗里出现这些字就不碰。 */
    private val DANGER = Regex(
        "协议|隐私|条款|授权|权限|允许|同意|支付|付款|购买|开通|订阅|充值|续费|会员|删除|卸载|清空|登录|密码|验证码|发送|发布|转账|银行|保存|退出不保存|放弃",
        RegexOption.IGNORE_CASE
    )

    /** 开屏广告的「跳过 3s」「3 跳过」也算「跳过」。 */
    fun norm(t: String): String = t.trim().replace(Regex("[\\s0-9sS秒|｜]+"), "")

    /** 太长的屏幕不是弹窗（是整个页面）：只有「跳过」广告例外。 */
    private const val MAX_TEXTS = 30

    /**
     * 纯逻辑：给屏幕上全部文字和可点的按钮文字，返回该点哪个；不该点返回 null。
     * texts 里包括按钮自己的字。
     */
    fun decide(texts: List<String>, buttons: List<String>): String? {
        val clean = texts.map { it.trim() }.filter { it.isNotEmpty() }
        val hit = buttons.map { norm(it) }.firstOrNull { it in SAFE } ?: return null
        // 除了白名单按钮自己，弹窗里的其他字都不能碰危险词
        if (clean.filter { norm(it) !in SAFE }.any { DANGER.containsMatchIn(it) }) return null
        val splash = hit == "跳过" || hit == "跳过广告"
        if (!splash && clean.size > MAX_TEXTS) return null
        return hit
    }

    /** 在当前屏幕上找白名单弹窗并关掉。关掉了返回点的是哪个字，否则 null。 */
    fun dismiss(service: FdsAccessibilityService): String? = try {
        val root = service.rootInActiveWindow
        val pkg = root?.packageName?.toString() ?: ""
        // 系统设置里「关闭」常常是开关状态，不自动点
        if (root == null || ScreenPrivacy.isProtected(pkg) || pkg.contains("settings", true) || pkg == "com.android.systemui") null
        else {
            val texts = ArrayList<String>()
            val buttons = ArrayList<Pair<String, AccessibilityNodeInfo>>()
            walk(root, texts, buttons, 0)
            val pick = decide(texts, buttons.map { it.first })
            val node = buttons.firstOrNull { it.first == pick }?.second
            if (pick != null && node != null && clickUp(node)) pick else null
        }
    } catch (e: Throwable) { null }

    private fun walk(n: AccessibilityNodeInfo, texts: MutableList<String>, buttons: MutableList<Pair<String, AccessibilityNodeInfo>>, depth: Int) {
        if (depth > 40 || texts.size > 200) return
        if (!n.isVisibleToUser) return
        val t = (n.text ?: n.contentDescription)?.toString()?.trim().orEmpty()
        if (t.isNotEmpty()) {
            texts.add(t)
            val k = norm(t)
            // 「关闭」必须本身就是可点的按钮（不是某一行里的状态文字）
            if (k in SAFE && (k != "关闭" || n.isClickable)) buttons.add(k to n)
        }
        for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, texts, buttons, depth + 1) }
    }

    private fun clickUp(n: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = n
        var hops = 0
        while (cur != null && hops < 4) {
            if (cur.isClickable) return cur.guardedAction(AccessibilityNodeInfo.ACTION_CLICK)
            cur = cur.parent
            hops++
        }
        return false
    }
}
