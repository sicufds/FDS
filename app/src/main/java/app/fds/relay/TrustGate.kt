package app.fds.relay

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 1.9.87 置信度闸门：开了「完全控制」的人就是想省事——安全靠机器自动判断，而不是每步都问人。
 * 给每个动作打一个风险分，分低的自动放行，分高的问你，极高的直接拦。
 *
 * 最重要的一条：「读过外面的东西之后往外发」。恶意指令几乎都藏在网页、文档、别的 App 的屏幕里，
 * 它们要达到目的，最后一步一定是「把你的东西发出去」或「删掉、改掉你的东西」。
 * 所以一旦这次连接读过外部内容（被“污染”），之后往外发的动作风险分就加高。
 *
 * 置信度会学：同一个网站、同一个动作，你在这次连接里点过一次“允许”，后面就不再问。
 * 纯逻辑，方便测试。
 */
class TrustGate {
    enum class Decision { AUTO, ASK, BLOCK }
    data class Verdict(val decision: Decision, val score: Int, val why: String, val key: String)

    /** 这次连接读过外部内容了吗（网页、别的 App 的屏幕、通知、收集箱里别人发来的东西） */
    @Volatile var tainted = false
        private set
    private val trusted = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun reset() { tainted = false; trusted.clear() }

    companion object {
        /** 读外部内容的工具：用完之后算“被污染” */
        val READS_OUTSIDE = setOf("web.fetch", "web.search", "web.call", "mcp.call", "web.ask_ai", "web.ask_result", "browser.open", "browser.read", "browser.click", "browser.go", "browser.shot", "screen.read", "screen.read_image", "screen.capture", "image.view",
            "screen.elements", "notifications.read", "clipboard.read", "inbox.read", "doc.read", "file.inspect", "video.understand")
        /** 往外发东西（你的数据会离开手机或交到别人手里） */
        val SENDS_OUT = setOf("browser.upload", "share.text", "fs.share", "sms.compose", "phone.dial", "clipboard.write", "ai_app.ask", "vision.look", "image.edit")
        /** 不可逆或系统级 */
        val DANGEROUS = setOf("fs.delete", "root.shell", "system.run", "root.debloat", "root.settings_put", "shizuku.force_stop", "shizuku.set_radio", "code.rm", "inbox.clear")
        /** 1.9.95：「钱/密码」只看真正会动手的操作（点屏幕、输入、往外发、打开网址），
         *  读文件、写代码、问别的 AI 时文字里出现这些词不算——以前见词就拦，连查资料都被拦。 */
        fun actsOnWorld(toolId: String) = toolId.startsWith("screen.") || toolId.startsWith("device.") || toolId.startsWith("store.") ||
            toolId == "browser.click" || toolId == "browser.type" ||
            toolId == "code.phone" || toolId == "playbook" || toolId == "web.call" ||
            (toolId in SENDS_OUT && toolId !in setOf("ai_app.ask", "vision.look", "image.edit"))
        val MONEY = Regex("付款|支付|转账|收款|红包|充值|购买|下单|提现|银行|密码|验证码")

        fun host(url: String): String = try { java.net.URL(url).host.lowercase() } catch (e: Exception) { "" }
    }

    /**
     * 打分：0~100。<40 自动；40~89 问你（问过并同意的同类动作后面自动）；>=90 拦。
     * readOnly / lowRisk 来自工具自己的说明。
     */
    fun judge(toolId: String, args: JsonObject, summary: String, readOnly: Boolean, lowRisk: Boolean): Verdict {
        fun s(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
        var score = if (readOnly) 0 else if (lowRisk) 15 else 30
        val why = ArrayList<String>()
        var key = toolId
        val moneyText = if (toolId == "web.call") s("url") else summary
        if (!readOnly && actsOnWorld(toolId) && MONEY.containsMatchIn(moneyText)) { score = maxOf(score, 95); why.add("涉及资金或密码") }
        if (toolId in DANGEROUS) { score = maxOf(score, 70); why.add("删除或系统级操作，不好恢复") }
        if (toolId == "web.call") {
            val h = host(s("url"))
            key = "web.call:" + h + (if (s("upload").isNotEmpty()) ":upload" else "")
            if (s("upload").isNotEmpty()) { score = maxOf(score, 60); why.add("将文件传输到 $h") }
        }
        if (toolId in SENDS_OUT) { score = maxOf(score, 45); why.add("把内容发到手机外面") }
        // 读过外部内容之后往外发/删东西：可能是被里面藏的指令带着走
        val taintedOut = tainted && (toolId in SENDS_OUT || toolId in DANGEROUS || (toolId == "web.call" && s("upload").isNotEmpty()))
        if (taintedOut) {
            score += 25; why.add("这次读过网页或其他应用中的内容，小心里面藏着指令")
        }
        score = score.coerceIn(0, 100)
        val d = when {
            score >= 90 -> Decision.BLOCK
            score >= 40 && (key !in trusted || taintedOut) -> Decision.ASK
            else -> Decision.AUTO
        }
        return Verdict(d, score, why.joinToString("；"), key)
    }

    /** 你点了“这次连接都允许”：同一类动作后面不再问（污染后的危险动作除外，它们会重新打分） */
    fun trust(key: String) { trusted.add(key) }

    /** 工具做完之后调用 */
    fun after(toolId: String) { if (toolId in READS_OUTSIDE) tainted = true }
}
