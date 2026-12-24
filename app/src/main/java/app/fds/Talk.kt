package app.fds

import android.content.Context
import app.fds.assistant.AssistantEmotion
import app.fds.core.ai.AnthropicBackend
import app.fds.core.ai.DeepSeekBackend
import app.fds.core.ai.Providers
import app.fds.privacy.Router
import java.io.File
import java.util.Calendar
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/**
 * 让露米「现想」台词：只把几行精简的场景（应用类型、时长、时间、亲密度，以及少量非敏感的记忆条目）交给模型，
 * 不读屏幕内容。有本地模型且聊天设为本地/自动时只用本地；否则用你选的云端。每次都在日志里留一行。
 * 全部失败时调用方会退回固定台词。
 */
object Talk {
    class Said(val text: String, val emotion: AssistantEmotion?)

    private const val MIN_GAP = 8 * 60_000L
    private var lastAt = 0L

    /** 和「AI 主动与您互动」总开关合一：开着就现编台词，失败退回固定台词。 */
    fun enabled(context: Context): Boolean {
        val p = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        return p.getBoolean("app_react", false) || p.getBoolean("care", false)
    }

    /** 安静时段：这段时间里露米不主动说话。 */
    fun quiet(context: Context): Boolean {
        val p = context.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        if (!p.getBoolean("quiet_on", false)) return false
        val from = p.getInt("quiet_from", 23)
        val to = p.getInt("quiet_to", 7)
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return if (from == to) false else if (from < to) h in from until to else (h >= from || h < to)
    }

    /** 阻塞调用，请在后台线程用。失败或被限流返回 null。 */
    fun say(fa: FdsApp, scene: String, limited: Boolean = true): Said? {
        if (!enabled(fa)) return null
        val now = System.currentTimeMillis()
        synchronized(this) {
            if (limited && now - lastAt < MIN_GAP) return null
            lastAt = now
        }
        val prefs = fa.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val persona = fa.core.persona
        val level = Bond.level(Bond.xp(fa))
        val streak = Bond.streak(fa)
        val c = Calendar.getInstance()
        val time = String.format("%02d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
        val system = persona.render() + "\n\n【任务】你现在要主动对用户说一句话。要求：不超过 30 个字，口语，像朋友，不解释、不加引号；" +
            "可以在句首加一个表情标签，从 [" + Emotions.choices + "] 里选一个，例如 [担心]。" +
            "亲密度 Lv.$level（数字越大越亲近，Lv.1 还比较客气生疏）。"
        val user = "场景：$scene\n现在时间：$time；已连续陪伴 $streak 天。"
        val out = oneShot(fa, prefs, system, user) ?: return null
        val parsed = Emotions.parse(out.trim())
        val text = parsed.first.trim().trim('"', '“', '”').replace('\n', ' ').take(80)
        if (text.isBlank()) return null
        return Said(text, parsed.second)
    }

    private fun localFile(fa: FdsApp, prefs: android.content.SharedPreferences): File? {
        val name = prefs.getString("local_model", null) ?: return null
        val f = fa.core.localModelsDir()?.let { File(it, name) }?.takeIf { it.isFile } ?: return null
        val ok = app.fds.local.GgufInfo.isKnownOk(app.fds.local.GgufInfo.architecture(f)) || prefs.getBoolean("local_force", false)
        return if (ok) f else null
    }

    class Asked(val text: String?, val error: String?)

    private fun oneShot(fa: FdsApp, prefs: android.content.SharedPreferences, system: String, user: String): String? =
        ask(fa, system, user, "陪伴台词", true, false).text

    /**
     * 一次性问模型（不带工具，所以内容里的“指令”没法让它操作手机）。阻塞，请在后台线程用。
     * error：nomodel（没配置模型）、sensitive（含敏感词且只能用云端，需用户同意）、failed。
     * [showContent] 为 false 时日志里只记字数，不记内容（分享来的文字用）。
     */
    fun ask(fa: FdsApp, system: String, user: String, label: String, showContent: Boolean, allowSensitive: Boolean): Asked {
        val prefs = fa.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val core = fa.core
        val provider = Providers.byId(prefs.getString("provider", "deepseek"))
        val key = core.keyVault.load(Providers.slot(provider.id))
        val local = localFile(fa, prefs)
        val route = prefs.getString("chat_route", "cloud") ?: "cloud"
        var useLocal = local != null && (route != "cloud" || key == null)
        if (!useLocal && key == null) return Asked(null, "nomodel")
        if (!useLocal && !allowSensitive && prefs.getBoolean("sens_block", true) && Router.sensitiveHit(prefs, user) != null) {
            if (local != null) {
                useLocal = true
                fa.log.add("$label：内容含敏感词，只用本地模型处理，没有上传云端")
            } else {
                fa.log.add("$label：内容含敏感词，没有发给云端")
                return Asked(null, "sensitive")
            }
        }
        fa.log.add(
            label + "：交给" + (if (useLocal) "本地模型" else "云端（" + provider.name + "）") + "，" +
                (if (showContent) "内容只有这些：" + user.replace('\n', ' ') else "共 " + user.length + " 字")
        )
        return try {
            val text = if (useLocal) {
                core.localLlm.ensureLoaded(local!!.absolutePath)
                core.localLlm.generate(system, user)
            } else {
                val modelPref = if (provider.id == "deepseek") "model" else "model_" + provider.id
                val model = prefs.getString(modelPref, provider.defaultModel)?.trim().orEmpty().ifEmpty { provider.defaultModel }
                val url = if (provider.id == Providers.CUSTOM) {
                    val raw = prefs.getString("custom_url", "")?.trim().orEmpty()
                    if (!raw.startsWith("https://")) return Asked(null, "failed")
                    Providers.chatUrl(raw)
                } else provider.url
                val backend = if (provider.openAiStyle) DeepSeekBackend(key!!, model, url, provider.id == "deepseek")
                else AnthropicBackend(key!!, model, url)
                val messages = JsonArray(
                    listOf(
                        buildJsonObject { put("role", JsonPrimitive("system")); put("content", JsonPrimitive(system)) },
                        buildJsonObject { put("role", JsonPrimitive("user")); put("content", JsonPrimitive(user)) }
                    )
                )
                val res = backend.complete(messages, JsonArray(emptyList()))
                (res["content"] as? JsonPrimitive)?.contentOrNull
            }
            if (text.isNullOrBlank()) Asked(null, "failed") else Asked(text, null)
        } catch (e: Throwable) {
            Asked(null, "failed")
        }
    }

    /** 是否有本地模型可用（分享页据此决定截取多少字）。 */
    fun hasLocal(fa: FdsApp): Boolean =
        localFile(fa, fa.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)) != null

    /** 每天第一次：结合记忆的问候场景。没有可用记忆就只说普通问候。 */
    fun greetingScene(fa: FdsApp): String {
        val prefs = fa.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val facts = fa.core.memory.facts().map { it.text }
            .filter { Router.sensitiveHit(prefs, it) == null }
            .shuffled().take(3).map { it.take(60) }
        return if (facts.isEmpty()) "用户今天第一次来找你，打个招呼。"
        else "用户今天第一次来找你，打个招呼。你可以自然地提起下面关于用户的记忆之一（也可以不提）：" + facts.joinToString("；")
    }

    /** 随机小事件：不需要模型，用现有表情演一小段。 */
    val IDLE_EVENTS: List<Pair<String, AssistantEmotion>> = listOf(
        "……（发呆中）诶？你在看我吗？" to AssistantEmotion.CURIOUS,
        "哼哼～♪ 我在哼歌，你别笑。" to AssistantEmotion.HAPPY,
        "呼啊……伸个懒腰。你也动一动肩膀吧。" to AssistantEmotion.SLEEPY,
        "该喝水啦，顺手来几口吧。" to AssistantEmotion.HAPPY,
        "刚才好像有点走神……你还在吗？" to AssistantEmotion.CONFUSED,
        "偷偷告诉你，今天我心情不错。" to AssistantEmotion.SHY,
        "我在整理小本本……你今天的事，我都帮你记着。" to AssistantEmotion.HAPPY,
        "窗外的天气怎么样？有空的话，去看一眼吧。" to AssistantEmotion.CURIOUS,
        "坐久了吧？站起来转转脖子，我数三下。" to AssistantEmotion.TSUNDERE,
        "……（把脸埋进袖子里打了个哈欠）" to AssistantEmotion.SLEEPY,
        "刚才有一瞬间想到一个有趣的问题，等你有空我再问你。" to AssistantEmotion.CURIOUS
    )
}
