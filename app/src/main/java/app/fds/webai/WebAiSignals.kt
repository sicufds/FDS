package app.fds.webai

/** Recognises "you are out of quota / too many requests" messages in short banners or replies. */
object WebAiSignals {
    private val LIMIT = Regex(
        "达到.{0,8}上限|(次数|额度|配额|用量).{0,6}(用完|用尽|已满|不足|上限|耗尽)|请求(过于|太)频繁|操作(过于|太)频繁|请稍后重试|超出.{0,6}限制|" +
            "too many requests|rate limit|usage limit|message limit|reached.{0,25}limit|out of (messages|quota)|upgrade to (plus|pro)|try again later",
        RegexOption.IGNORE_CASE
    )

    /** Only short texts count: a long, normal answer that happens to mention a limit is not a quota error. */
    fun looksLikeLimit(text: String): Boolean {
        val t = text.trim()
        return t.isNotEmpty() && t.length <= 300 && LIMIT.containsMatchIn(t)
    }
}
