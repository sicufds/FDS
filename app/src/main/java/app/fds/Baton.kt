package app.fds

/** 人和 AI 半路交接时说的话。 */
internal object Baton {
    /** 用户暂停后点了「继续」。暂停时他多半自己动过手机。 */
    const val RESUMED = "我刚才暂停期间可能操作过手机。请先查看当前状态，从此处继续，已完成的部分不要重做。"

    /** 用户自己做到一半，从悬浮窗交给 AI。want：他补的一句话，可以不写。 */
    fun take(want: String): String {
        val w = want.trim()
        return (if (w.isEmpty()) "我在手机上做到一半，你接着做完。" else "$w\n（我已做了一部分，你接着做完。）") +
            "\n先看现在的屏幕，弄清楚做到哪一步，从这里往下做，已做好的不要重做，也不要先退回桌面。" +
            if (w.isEmpty()) "从屏幕看不出我要做什么，就先问我。" else ""
    }
}
