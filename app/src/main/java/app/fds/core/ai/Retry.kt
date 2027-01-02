package app.fds.core.ai

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** 请求 AI 失败后还试不试、等多久。没有网络和服务商繁忙是两回事：没有网络等再久也没用，很快就告诉用户，由他重新发送。 */
internal object Retry {
    enum class Why(val label: String) { OFFLINE("网络不可用"), SLOW("AI 响应超时"), BUSY("服务商繁忙") }

    /** 没有网络时的说明。换别家云端 AI 也一样连不上，见到它就不提换。 */
    const val NO_NET = "网络不可用，请检查网络或 Wi-Fi 后重试。"

    fun why(e: Exception?): Why? = when {
        e is UnknownHostException || e is ConnectException || e is NoRouteToHostException -> Why.OFFLINE
        e is SocketTimeoutException -> Why.SLOW
        e?.message.orEmpty().let { m -> "访问量过大" in m || "太频繁" in m || Regex("（(429|5\\d\\d)）").containsMatchIn(m) } -> Why.BUSY
        else -> null
    }
    /** 第 attempt 次失败（从 0 数）之后等几秒再试；空 = 不再试。working：任务已经做到一半，服务商繁忙时多等一次。 */
    fun wait(e: Exception?, attempt: Int, working: Boolean = false): Int? = waits(why(e), working).getOrNull(attempt)
    fun times(e: Exception?, working: Boolean = false) = waits(why(e), working).size
    private fun waits(w: Why?, working: Boolean) = when (w) {
        Why.OFFLINE -> listOf(1, 3)
        Why.SLOW -> listOf(2)   // 每次超时本身就等了很久
        Why.BUSY -> if (working) listOf(3, 6, 12, 20) else listOf(3, 6, 12)
        null -> emptyList()
    }
}

/** 服务商的安全审核没通过。和连不上是两回事：不重试，不提网络和密钥，也不自动换成别的模型。 */
internal object Review {
    const val HEAD = "未通过 AI 服务商的安全审核"
    private const val TAIL = "这不是网络、密钥或手机的故障，原样重新发送通常仍会被拒绝。可更换表述后再发送，或在「模型」页更换其他 AI。"
    const val ASKED = "$HEAD：消息或此前的对话中有内容被判定为敏感，服务商已拒绝回答。$TAIL"
    const val ANSWERED = "$HEAD：回答中有内容被判定为敏感，服务商已将其撤回。$TAIL"

    class Refused(message: String) : java.io.IOException(message)

    private val MARKS = listOf("Content Exists Risk", "content_filter", "content_policy_violation", "data_inspection_failed")
    /** 服务商返回的错误是不是审核没通过。 */
    fun hit(code: Int, detail: String) = code in 400..499 && MARKS.any { detail.contains(it, ignoreCase = true) }
    /** 正常返回但结尾说明被拦下：DeepSeek 和 OpenAI 格式是 content_filter，Anthropic 格式是 refusal。 */
    fun ended(reason: String?) = reason == "content_filter" || reason == "refusal"
    /** 是不是这类结果，带不带「连接 AI 失败：」都认。 */
    fun isOne(answer: String) = answer.removePrefix("连接 AI 失败：").startsWith(HEAD)
}

/** 主力模型自己能不能看图。能看的直接把图随消息发过去，不再经过另外配置的看图模型。 */
internal object Sight {
    /** 依据 DeepSeek 官方文档（api-docs.deepseek.com/guides/vision）。 */
    private val DEEPSEEK = setOf("deepseek-flash", "deepseek-v4-flash-vision-exp")
    fun direct(provider: String, model: String) = provider == "deepseek" && model.trim().lowercase() in DEEPSEEK
}
