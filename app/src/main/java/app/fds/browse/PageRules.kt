package app.fds.browse

import app.fds.core.cage.CageTarget
import app.fds.core.cage.Kind

/**
 * 内置浏览器里哪些网站不碰、哪些按钮不替用户按。只看网址和按钮上的字，任何权限级别都一样。
 * 网页是别人写的，按钮上的字也可能骗人；这里是保守的下限，不能保证认出每一个。
 */
internal object PageRules {
    /** 网页版 AI：登录的是用户的账号，能力可能比来访的智能体大。要请教它们走 web.ask_ai，那里按两边中更严的权限算。 */
    private val AI = setOf("chatgpt.com", "openai.com", "claude.ai", "gemini.google.com", "aistudio.google.com", "doubao.com", "qianwen.com", "tongyi.com", "tongyi.aliyun.com",
        "deepseek.com", "kimi.com", "moonshot.cn", "grok.com", "copilot.microsoft.com", "poe.com", "perplexity.ai", "yuanbao.tencent.com", "chatglm.cn", "metaso.cn", "manus.im")
    /** 付款、银行。 */
    private val MONEY = setOf("alipay.com", "paypal.com", "stripe.com", "pay.weixin.qq.com", "wechatpay.cn", "tenpay.com", "pay.qq.com", "unionpay.com", "95516.com", "pay.google.com", "payments.google.com",
        "wallet.google.com", "icbc.com.cn", "ccb.com", "boc.cn", "abchina.com", "bankcomm.com", "psbc.com", "cib.com.cn", "spdb.com.cn", "pingan.com", "wise.com", "revolut.com", "binance.com", "okx.com", "coinbase.com",
        "eastmoney.com", "futunn.com", "chase.com", "wellsfargo.com", "citi.com", "hsbc.com")
    private val MONEY_WORD = Regex("(^|[.-])(e?bank|banking|ebanking|pay|payment|payments|checkout|cashier|wallet)([.-]|$)|bank\\.")
    /** 账号和安全设置：改一下就可能丢掉整个账号。 */
    private val ACCOUNT = setOf("accounts.google.com", "myaccount.google.com", "appleid.apple.com", "account.apple.com", "account.microsoft.com", "login.live.com", "aq.qq.com", "id.qq.com")
    /** 用户自己的社交账号：只看，不替他发、不替他表态。X 明文禁止脚本操作网站，B 站限制自动程序。 */
    private val SOCIAL = setOf("x.com", "twitter.com", "weibo.com", "weibo.cn", "bilibili.com", "facebook.com", "messenger.com", "instagram.com", "threads.net", "threads.com", "reddit.com", "linkedin.com", "zhihu.com", "douban.com",
        "xiaohongshu.com", "douyin.com", "tiktok.com", "kuaishou.com", "tieba.baidu.com", "discord.com", "telegram.org", "web.whatsapp.com", "wx.qq.com", "qzone.qq.com", "tumblr.com", "pinterest.com", "mail.qq.com", "mail.google.com",
        "outlook.live.com", "mail.163.com", "mail.126.com", "bsky.app", "youtube.com")

    private fun Set<String>.hold(h: String) = any { CageTarget.within(Kind.SITE, h, it) }
    fun social(host: String) = SOCIAL.hold(host)

    /** 整个网站都不进。返回理由；空 = 可以。 */
    fun site(host: String): String? = when {
        AI.hold(host) -> "网页版 AI 不在这里用，要请教它就用 web.ask_ai"
        MONEY.hold(host) || MONEY_WORD.containsMatchIn(host) -> "这是付款或银行网站，FDS 不替用户进去。请用户自己来"
        ACCOUNT.hold(host) -> "这是账号登录和安全页面，只能由用户自己操作。请他打开内置浏览器自己登录"
        else -> null
    }
    /** 本机和局域网。只看写出来的地址，不查域名。 */
    fun inside(host: String): Boolean { val h = host.lowercase().trim('[', ']').trimEnd('.')
        if (h.isEmpty() || h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".internal") || ':' in h) return true
        val p = h.split('.').map { it.toIntOrNull() }; if (h.all { it.isDigit() } || h.startsWith("0x")) return true
        if (p.size != 4 || p.any { it == null }) return false
        val (a, b) = p[0]!! to p[1]!!; return a == 0 || a == 10 || a == 127 || a == 169 && b == 254 || a == 172 && b in 16..31 || a == 192 && b == 168 || a == 100 && b in 64..127 || a >= 224 }

    /** 「证明你是真人」的框：智能体不碰。 */
    private val HUMAN = setOf("recaptcha.net", "hcaptcha.com", "challenges.cloudflare.com", "arkoselabs.com", "funcaptcha.com", "geetest.com", "captcha.qq.com", "captcha.gtimg.com", "captcha-delivery.com")
    private val ADS = setOf("doubleclick.net", "googlesyndication.com", "googletagmanager.com", "google-analytics.com", "adnxs.com", "taboola.com", "outbrain.com", "criteo.com", "criteo.net", "amazon-adsystem.com", "pos.baidu.com", "cpro.baidu.com", "tanx.com", "adsrvr.org", "rubiconproject.com", "pubmatic.com")
    fun ad(hosts: Collection<String>) = hosts.any { ADS.hold(it) }
    /** 嵌在网页里的这一块看不看。 */
    fun frame(host: String, url: String = ""): String? = if (HUMAN.hold(host) || CageTarget.within(Kind.SITE, host, "google.com") && "/recaptcha/" in url) "这是「证明你是真人」的检查，只能由用户自己做" else site(host)

    /** 页面里的一个东西。 */
    class Item(val kind: String, val label: String, val value: String = "", val secret: Boolean = false, val search: Boolean = false, val submit: Boolean = false, val to: String = "", val off: Boolean = false, val on: Boolean? = null)

    private val PAY = Regex("付款|支付|转账|充值|购买|下单|结算|提交订单|提现|立即开通|\\b(pay|buy|purchase|checkout|place order|subscribe now|transfer|donate)\\b", RegexOption.IGNORE_CASE)
    private val SEND_ZH = listOf("发送", "发布", "发表", "发帖", "发推", "投稿", "转推", "转发", "点赞", "喜欢", "关注", "订阅", "收藏", "加好友", "好友申请", "投币", "三连", "打赏", "充电", "送礼", "赞赏", "回复", "评论", "私信", "举报", "拉黑", "屏蔽", "删除")
    private val SEND_EN = setOf("send", "post", "tweet", "repost", "retweet", "like", "unlike", "follow", "unfollow", "share", "reply", "comment", "subscribe", "bookmark", "block", "mute", "report", "delete", "upvote", "downvote", "join", "connect", "react")
    const val VIEW_ONLY = "这是用户自己的社交账号，内置浏览器里只看不发：发送、发布、点赞、关注、评论都由用户自己按。告诉用户要做什么、内容是什么，请他打开内置浏览器自己来。不要换其他办法点"

    /** 点这个东西行不行。返回不行的理由。 */
    fun click(host: String, i: Item): String? {
        if (i.off) return "它现在不能点（灰色）"
        if (i.secret) return "密码和验证码只能由用户自己填"
        if (i.kind == "选文件") return "这里要选手机中的文件，用 browser.upload 写上编号和文件"
        if (i.kind == "下拉") return "下拉用 browser.type 写选项的名字，不用点开"
        // 链接只是换个页面；到了那边再按那边的规矩判断
        val goes = i.kind == "链接" && i.to.isNotEmpty() && !i.to.startsWith("javascript", true)
        if (!goes && PAY.containsMatchIn(i.label)) return "涉及付款或购买，请用户自己来"
        if (goes && i.label.length <= 20 && PAY.containsMatchIn(i.label) && Regex("pay|checkout|order|cashier", RegexOption.IGNORE_CASE).containsMatchIn(i.to)) return "涉及付款或购买，请用户自己来"
        if (!social(host) || goes) return null
        if (i.kind == "输入框") return null
        val l = i.label.lowercase(); if (l.isEmpty()) return "$VIEW_ONLY（这个按钮没有文字，无法识别是做什么的）"
        if (l.length > 40) return null
        val w = l.split(Regex("[^a-z]+")).filter { it.isNotEmpty() }.toSet()
        return if (i.submit && !Regex("搜|search|查").containsMatchIn(l) || SEND_ZH.any { it in l } || SEND_EN.any { it in w }) VIEW_ONLY else null
    }

    /** 把手机里的文件交给这个网站行不行。有的网站选好就开始传，所以按「发出去」算。 */
    fun upload(host: String, i: Item): String? = if (social(host)) VIEW_ONLY else if (i.kind == "选文件") { if (i.off) "它现在不能用（灰色）" else null } else click(host, i)

    /** 往这里填字行不行。 */
    fun type(host: String, i: Item): String? = when {
        i.off -> "它现在不能填（灰色）"
        i.secret -> "密码和验证码只能由用户自己填。请他打开内置浏览器自己填，填好再接着做"
        social(host) && i.kind == "输入框" && !i.search -> VIEW_ONLY
        else -> null
    }
    /** 按回车行不行：在输入框里按回车常常等于发送。 */
    fun enter(host: String, i: Item?): String? = when {
        i == null || i.kind.isEmpty() -> null
        i.secret -> "密码和验证码只能由用户自己填"
        i.kind != "输入框" -> click(host, i)
        social(host) && !i.search -> VIEW_ONLY
        else -> null
    }
}
