package app.fds

import android.content.SharedPreferences

/**
 * 彩蛋：用户选了 OpenAI 的云端模型时，角色换成 GPT-chan「小G」（银白发、青绿眼）。
 * 不是自由换肤，只跟着服务商走。用户自己改过名字的话，名字不动，只换形象。
 */
object GptChan {
    const val NAME = "小G"
    const val LOOK = "银白色长发、青绿色眼睛、头顶有光环的少女"

    @Volatile
    var active: Boolean = false
        private set

    /** 美术画了这 16 个状态（前 8 个 + 第二批 8 个），其余状态借用最接近的一张。 */
    val OWN = setOf(
        "idle", "happy", "thinking", "working", "done", "error", "welcome", "sleep",
        "poked", "shy", "angry", "scared", "curious", "sleepy", "sad", "helpless"
    )

    private val FALLBACK = mapOf(
        "listening" to "thinking", "waiting" to "idle", "peek" to "idle",
        "held" to "happy", "stomp" to "angry", "blush" to "shy",
        "success" to "done", "tsun" to "angry", "confused" to "curious",
        "proud" to "done", "worried" to "scared", "surprised" to "scared"
    )

    fun spriteKey(state: String): String = if (state in OWN) state else FALLBACK[state] ?: "idle"

    /** 云端选了 OpenAI，或者订阅模式里用的是 ChatGPT 网页版，都算。 */
    fun isActive(provider: String?, source: String?, webSite: String? = null): Boolean = when (source ?: "cloud") {
        "cloud" -> provider == "openai"
        "web" -> webSite == "chatgpt"
        else -> false
    }

    /** 读开关并更新状态；服务商改动、发任务前、悬浮球刷新时都可以调。 */
    fun sync(prefs: SharedPreferences) {
        active = isActive(prefs.getString("provider", "deepseek"), prefs.getString("ai_source", "cloud"), prefs.getString("web_site", "deepseek"))
        PersonaStore.shown = PersonaStore.currentShown
    }
}
