package app.fds

import app.fds.assistant.AssistantEmotion

/** The AI may start a reply with a tag like "[开心]" to pick a facial expression. */
object Emotions {
    private val tags = linkedMapOf(
        "开心" to AssistantEmotion.HAPPY,
        "傲娇" to AssistantEmotion.TSUNDERE,
        "好奇" to AssistantEmotion.CURIOUS,
        "疑惑" to AssistantEmotion.CONFUSED,
        "害羞" to AssistantEmotion.SHY,
        "得意" to AssistantEmotion.PROUD,
        "担心" to AssistantEmotion.WORRIED,
        "困倦" to AssistantEmotion.SLEEPY,
        "生气" to AssistantEmotion.ANGRY,
        "惊讶" to AssistantEmotion.SURPRISED,
        "难过" to AssistantEmotion.SAD,
        "无奈" to AssistantEmotion.HELPLESS
    )

    /** For the system prompt: "开心|傲娇|..." */
    val choices: String = tags.keys.joinToString("|")

    private val leading = Regex("^\\s*[\\[【]([^\\]】]{1,4})[\\]】]\\s*")

    /** Splits a leading emotion tag off the text. Unknown tags are left alone. */
    fun parse(text: String): Pair<String, AssistantEmotion?> {
        val m = leading.find(text) ?: return text to null
        val emotion = tags[m.groupValues[1]] ?: return text to null
        return text.removeRange(m.range) to emotion
    }

    /** True if an AI answer is really an error message from FDS. */
    fun isFailure(answer: String): Boolean =
        answer.startsWith("连接 AI 失败") || Lines.isTrouble(answer) || answer.startsWith("发生错误") ||
            answer.startsWith("已有任务") || answer.startsWith("未配置 API Key")
}
