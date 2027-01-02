package app.fds

/**
 * 露米的固定台词：不走模型、不花 token。连不上网、没填 Key、任务超时这类提示用她的口吻说，
 * 每类有几句轮着来；问候也在这里。原始的失败原因会跟在后面括号里，方便排查。
 */
object Lines {
    private val NO_KEY = listOf(
        "未配置 API Key，请在「模型」页填写，该页提供获取指引。",
        "未配置密钥，请先在「模型」页填写 API Key。"
    )
    private val NO_LOCAL = listOf(
        "未选择本地模型，请在「模型」页导入并选择。"
    )
    private val STOPPED = listOf("已停止。", "已停止，可随时继续。")
    private val FAIL_NET = listOf(
        "网络不可用，无法连接云端。请检查 Wi-Fi 或移动数据后重试。",
        "云端未响应，请检查网络后重试。"
    )
    private val FAIL_GENERIC = listOf(
        "AI 连接失败，请稍后重试。",
        "云端连接失败。请稍后重试，或在「模型」页检查密钥和服务商。"
    )
    private val TIMEOUT = listOf(
        "任务执行时间过长，已停止。请将任务拆分后重试。"
    )
    private val SOON = listOf(
        "早上好。",
        "早上好。"
    )

    private fun <T> pick(l: List<T>): T = l[(Math.random() * l.size).toInt().coerceIn(0, l.size - 1)]

    fun noKey() = pick(NO_KEY)
    fun noLocal() = pick(NO_LOCAL)

    /** 是不是“出了状况”类的提示，用来让露米换成担心的表情。 */
    fun isTrouble(answer: String): Boolean =
        (NO_KEY + NO_LOCAL + FAIL_NET + FAIL_GENERIC + TIMEOUT).any { answer.startsWith(it) } || app.fds.core.ai.Review.isOne(answer)

    /** 停下时说的话。 */
    fun isStopped(answer: String): Boolean = STOPPED.any { answer.startsWith(it) }

    /** 把程序产生的生硬提示换成露米的话；其它回答原样返回。 */
    fun dress(a: String): String = when {
        a == "已停止" -> pick(STOPPED)
        a.startsWith("连接 AI 失败：") -> {
            val reason = a.removePrefix("连接 AI 失败：")
            val net = reason.contains("网络")
            // 审核没通过不是连接失败，只说审核
            if (app.fds.core.ai.Review.isOne(reason)) reason
            // 原因就是「网络不可用」时，上一句已经说了，不重复
            else if (reason == app.fds.core.ai.Retry.NO_NET) FAIL_NET[0] else pick(if (net) FAIL_NET else FAIL_GENERIC) + "\n（原因：" + reason + "）"
        }
        a.startsWith("任务跑了太久") -> pick(TIMEOUT)
        a.startsWith("未配置 API Key") -> pick(NO_KEY)
        else -> PersonaGuard.fix(a)
    }

    /** 每天第一次见面的固定问候（AI 现编失败或没开时用）。gapDays：距离上次来过了几天。 */
    fun greeting(hour: Int, gapDays: Int): String = when {
        gapDays >= 7 -> "欢迎回来，距上次使用已 $gapDays 天。"
        gapDays >= 3 -> "欢迎回来，距上次使用已 $gapDays 天。"
        hour in 5..10 -> pick(SOON)
        hour in 11..13 -> "中午好。"
        hour in 14..17 -> "下午好。"
        else -> "晚上好。"
    }
}
