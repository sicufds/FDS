package app.fds

/**
 * 露米的固定台词：不走模型、不花 token。连不上网、没填 Key、任务超时这类提示用她的口吻说，
 * 每类有几句轮着来；问候和“该抽签了”也在这里。原始的失败原因会跟在后面括号里，方便排查。
 */
object Lines {
    private val NO_KEY = listOf(
        "我这边还没有 API Key，没法思考呀。先去「模型」页保存一个吧，不知道怎么拿的话，那里有一步步的指引。",
        "还差一把钥匙：需要先在「模型」页保存 API Key，我才能开始工作。"
    )
    private val NO_LOCAL = listOf(
        "还没有选好本地模型。去「模型」页导入一个，再选中它，我就能离线陪你了。"
    )
    private val STOPPED = listOf("好的，已经停下了。", "收到，先停在这里。需要的话再叫我。")
    private val FAIL_NET = listOf(
        "手机好像没有网络，我暂时联系不上云端。检查一下 Wi-Fi 或流量，好了再叫我。",
        "网络不太通，云端那边没回应。你先看看网络，我等你。"
    )
    private val FAIL_GENERIC = listOf(
        "我这边没能连上 AI，不是你的问题。稍等一会儿再试一次吧。",
        "刚才联系云端失败了。可以稍后重试，或者去「模型」页检查一下 Key 和服务商。"
    )
    private val TIMEOUT = listOf(
        "这个任务花的时间太长了，我先停下来，免得一直占着手机。可以把任务拆小一点再交给我。"
    )
    private val FORTUNE = listOf(
        "今天还没抽签哦，要不要来看看今天的运势？",
        "晚上好～今日一签还在等你，抽完就休息吧。"
    )
    private val SOON = listOf(
        "早安。今天也一起慢慢来吧。",
        "新的一天开始了，先喝口水吧。"
    )

    private fun <T> pick(l: List<T>): T = l[(Math.random() * l.size).toInt().coerceIn(0, l.size - 1)]

    fun noKey() = pick(NO_KEY)
    fun noLocal() = pick(NO_LOCAL)
    fun fortuneNudge() = pick(FORTUNE)

    /** 是不是“出了状况”类的提示，用来让露米换成担心的表情。 */
    fun isTrouble(answer: String): Boolean =
        (NO_KEY + NO_LOCAL + FAIL_NET + FAIL_GENERIC + TIMEOUT).any { answer.startsWith(it) }

    /** 把程序产生的生硬提示换成露米的话；其它回答原样返回。 */
    fun dress(a: String): String = when {
        a == "已停止" -> pick(STOPPED)
        a.startsWith("连接 AI 失败：") -> {
            val reason = a.removePrefix("连接 AI 失败：")
            val net = reason.contains("连不上网") || reason.contains("网络")
            pick(if (net) FAIL_NET else FAIL_GENERIC) + "\n（原因：" + reason + "）"
        }
        a.startsWith("任务跑了太久") -> pick(TIMEOUT)
        a.startsWith("还没有 API Key") -> pick(NO_KEY)
        else -> PersonaGuard.fix(a)
    }

    /** 每天第一次见面的固定问候（AI 现编失败或没开时用）。gapDays：距离上次来过了几天。 */
    fun greeting(hour: Int, gapDays: Int): String = when {
        gapDays >= 7 -> "好久不见了，已经 $gapDays 天没来了。你回来，我很高兴。"
        gapDays >= 3 -> "你回来啦，隔了 $gapDays 天呢。最近还好吗？"
        hour in 5..10 -> pick(SOON)
        hour in 11..13 -> "中午好。记得按时吃饭，别对付。"
        hour in 14..17 -> "下午好。累了就起来动一动。"
        else -> "晚上好。今天辛苦了，别熬太晚。"
    }
}
