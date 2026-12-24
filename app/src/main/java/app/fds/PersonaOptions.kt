package app.fds

/** 1.9.196：人设的选项（语气 / 回答长短 / 主动程度）和它们翻译成的提示。纯逻辑，有测试。 */
object Options {
    val TONES = listOf("正式", "自然", "活泼")
    val LENGTHS = listOf("简短", "适中", "详细")
    val INITIATIVES = listOf("多问我", "拿不准才问", "尽量自己做完")

    private val TONE_TEXT = listOf("说话正式、书面一些。", "说话自然、口语化。", "说话活泼、有点俏皮。")
    private val LEN_TEXT = listOf("回答尽量简短，结论先说。", "回答长短适中。", "回答可以详细，讲清楚原因和步骤。")
    // 「多问我」也只调整询问频率：做不做、能不能做仍由 FDS 的安全规则决定
    private val INIT_TEXT = listOf(
        "关键步骤前用 user.ask 问一下用户的意见。",
        "只读和能撤回的事直接做，拿不准的才用 user.ask 问。",
        "尽量自己把事做完，只在实在没法决定时才问。")

    fun text(tone: Int, length: Int, initiative: Int): String =
        "【用户选的习惯】" + TONE_TEXT[tone.coerceIn(0, 2)] + LEN_TEXT[length.coerceIn(0, 2)] + INIT_TEXT[initiative.coerceIn(0, 2)] + "\n"
}
