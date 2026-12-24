package app.fds.tools.device

/** 从另一个 AI App 的屏幕文字里，挑出它对我们那句话的回复。纯逻辑，方便测试。 */
object AiAppReply {
    /** 界面按钮、免责声明之类，不算回复内容。 */
    val CHROME = setOf(
        "复制", "重新生成", "重试", "点赞", "点踩", "分享", "朗读", "语音", "继续", "发送", "停止", "停止生成", "停止回答",
        "Copy", "Regenerate", "Share", "Send", "Stop", "Stop generating", "Retry",
        "内容由AI生成，仅供参考", "内容由 AI 生成，仅供参考", "内容由AI生成", "AI生成内容仅供参考",
        "深度思考", "联网搜索", "新对话", "新建对话", "新聊天"
    )

    /** 这些词出现，说明对方还在生成。 */
    private val GENERATING = listOf("停止生成", "停止回答", "Stop generating", "正在思考", "思考中", "正在生成", "生成中", "正在搜索")
    private val STOP_EXACT = setOf("停止", "Stop")

    fun isGenerating(texts: List<String>): Boolean = texts.any { t ->
        t in STOP_EXACT || (t.length <= 12 && GENERATING.any { g -> t.contains(g, ignoreCase = true) })
    }

    /** 登录、验证码、充值之类：需要用户自己处理。 */
    private val NEED_USER = listOf("登录", "验证码", "充值", "开通会员", "购买", "订阅", "Log in", "Sign in", "Subscribe")

    fun needsUser(texts: List<String>): String? =
        texts.firstOrNull { t -> t.length <= 20 && NEED_USER.any { t.contains(it, ignoreCase = true) } }

    /**
     * before: 发送前屏幕上的文字；after: 现在屏幕上的文字（自上而下）；task: 我们发出去的话。
     * 有我们那句话就取它后面的全部，否则取发送后新出现的文字。
     */
    fun extract(before: List<String>, after: List<String>, task: String): List<String> {
        val key = task.trim().take(12)
        val idx = if (key.isNotEmpty()) after.indexOfLast { it.contains(key) } else -1
        val tail = if (idx >= 0) {
            after.drop(idx + 1)
        } else {
            val seen = before.toSet()
            after.filter { it !in seen }
        }
        val out = ArrayList<String>()
        for (t in tail) {
            if (t in CHROME) continue
            if (out.isNotEmpty() && out.last() == t) continue
            out.add(t)
        }
        return out
    }
}
