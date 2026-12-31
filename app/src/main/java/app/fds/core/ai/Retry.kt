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

/** 主力模型自己能不能看图。能看的直接把图随消息发过去，不再经过另外配置的看图模型。 */
internal object Sight {
    /** 依据 DeepSeek 官方文档（api-docs.deepseek.com/guides/vision）。 */
    private val DEEPSEEK = setOf("deepseek-flash", "deepseek-v4-flash-vision-exp")
    fun direct(provider: String, model: String) = provider == "deepseek" && model.trim().lowercase() in DEEPSEEK
}
