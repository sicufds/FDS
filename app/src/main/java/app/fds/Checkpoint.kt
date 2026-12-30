package app.fds

import android.content.SharedPreferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** 任务断点：目标 + 最近做过的步骤摘要（不存整段对话）。 */
data class Cp(val goal: String, val startedAt: Long, val steps: List<String>, val count: Int, val paused: Boolean, val by: String = "", val why: String = "",
              /** 1.9.96：已经开始、还没拿到结果的那一步。中断在这里 = 不知道做没做成，恢复时必须先检查。 */
              val pending: String = "")

/**
 * 任务断点与恢复：每做完一步记一行；任务正常结束或你主动停止就删掉；
 * 被系统杀掉、断网出错、暂停后离开，下次打开 FDS 首页会出现“继续 / 放弃”。
 * 继续时不重放整段对话，只把目标和最近几步摘要交给 AI，并要求它先检查现状、别重复有副作用的步骤。
 */
object Checkpoint {
    const val KEY = "task_checkpoint"
    const val RESUME_TAG = "【断点恢复】"
    const val KEEP = 30
    /** 任务原话最多存这么长。超过时写明截断了，不能让 AI 以为看到的就是全部。 */
    const val GOAL = 4000
    fun whole(goal: String): String { val g = goal.trim(); return if (g.length <= GOAL) g else g.take(GOAL) + "\n（原文共 ${g.length} 字，以上仅为前 $GOAL 字。涉及后面的内容时先问用户）" }
    private const val STALE_MS = 3L * 24 * 3600 * 1000
    private val RISKY = Regex("发送|发布|付款|支付|转账|下单|提交|删除|下载|保存|购买|上传|分享|移动|推送|短信|share|sms|delete|upload|push|ship", RegexOption.IGNORE_CASE)

    fun begin(goal: String, now: Long, by: String = "") = Cp(whole(goal), now, emptyList(), 0, false, by)

    fun addStep(cp: Cp, line: String) = cp.copy(steps = (cp.steps + line.trim().take(100)).takeLast(KEEP), count = cp.count + 1, pending = "")

    fun withPending(cp: Cp, label: String) = cp.copy(pending = label.trim().take(100))

    /** 工具真正开始执行前由 FDS 调用（正在跑的任务会把它记成 pending）。 */
    @Volatile var onStart: ((String) -> Unit)? = null

    fun label(toolId: String, args: JsonObject): String {
        val k = listOf("path", "text", "url", "package", "action", "to", "query").firstNotNullOfOrNull { (args[it] as? JsonPrimitive)?.contentOrNull?.takeIf { v -> v.isNotBlank() } }
        return toolId + (if (k != null) "：" + k.take(60) else "")
    }

    fun withPaused(cp: Cp, paused: Boolean) = cp.copy(paused = paused)

    /** 换了一个 AI 接着做：记下现在是谁在做。 */
    fun withBy(cp: Cp, by: String) = cp.copy(by = by, why = "")

    fun withGoal(cp: Cp, goal: String) = cp.copy(goal = whole(goal))

    fun withWhy(cp: Cp, why: String) = cp.copy(why = why.trim().take(120))

    fun isStale(cp: Cp, now: Long) = now - cp.startedAt > STALE_MS

    /** 做过的、有副作用的步骤（发送、付款、删除、下载、保存…）：恢复时不能重做。 */
    fun sideEffects(cp: Cp): List<String> = cp.steps.filter { RISKY.containsMatchIn(it) }.takeLast(8)

    /**
     * relayTo 不为空 = 换一个 AI 接手：交接单由 FDS 自己记的进度生成（目标、做过的步骤和结果、有副作用的步骤、停下的原因），
     * 不需要上一个 AI 配合——它就算服务器出错、没额度了，进度也都在。
     */
    fun resumePrompt(cp: Cp, relayTo: String? = null): String {
        val sb = StringBuilder()
        if (relayTo != null) {
            sb.append(RESUME_TAG).append("【任务接力】")
            sb.append("上一个 AI").append(if (cp.by.isNotBlank()) "（" + cp.by + "）" else "").append("未能做完这个任务")
            sb.append(if (cp.why.isNotBlank()) "，原因：" + cp.why else "（已中断或暂停）")
            sb.append("。现在由你（").append(relayTo).append("）接手，请接着做。").append('\n')
        } else {
            sb.append(RESUME_TAG).append("上次的任务未完成（FDS 可能被系统关闭，或在暂停后离开）。\\n".replace("\\n", "\n"))
        }
        sb.append("原任务：").append(cp.goal).append('\n')
        sb.append("上次已做到第 ").append(cp.count).append(" 步")
        if (cp.steps.isNotEmpty()) {
            sb.append("，最近做过的：\n")
            cp.steps.takeLast(8).forEachIndexed { i, s -> sb.append(i + 1).append(". ").append(s).append('\n') }
        } else sb.append("。\n")
        val risky = sideEffects(cp)
        if (risky.isNotEmpty()) {
            sb.append("其中这些有副作用，已做过，不要重复：\n")
            risky.forEach { sb.append("- ").append(it).append('\n') }
        }
        if (cp.pending.isNotBlank()) {
            sb.append("注意：最后一步「").append(cp.pending).append("」已开始执行，但没来得及拿到结果就被中断了——它可能已做成了。")
            sb.append("必须先检查它的结果是否已存在；如果它会发东西、删东西、传东西，而你查不清楚，就用 user.ask 问用户，不要直接重做。\n".replace("\\n", "\n"))
        }
        sb.append("如果之前列过步骤清单，先用 task.steps show 看做到第几步，从没完成的那步接着做。")
        sb.append("请先看现在手机停在哪、哪些已完成了（比如用 screen.read，或检查文件、消息是否已存在），确认以后只做剩下的；不确定某一步有没有做过时，先检查结果，别直接重做。")
        return sb.toString()
    }

    fun toJson(cp: Cp): String = buildJsonObject {
        put("goal", cp.goal)
        put("start", cp.startedAt)
        put("count", cp.count)
        put("paused", cp.paused)
        put("by", cp.by)
        put("why", cp.why)
        put("pending", cp.pending)
        put("steps", JsonArray(cp.steps.map { JsonPrimitive(it) }))
    }.toString()

    fun parse(text: String): Cp? {
        val o = Json.parseToJsonElement(text) as? JsonObject ?: return null
        val goal = (o["goal"] as? JsonPrimitive)?.contentOrNull ?: return null
        if (goal.isBlank()) return null
        return Cp(
            goal,
            (o["start"] as? JsonPrimitive)?.longOrNull ?: 0L,
            ((o["steps"] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
            (o["count"] as? JsonPrimitive)?.intOrNull ?: 0,
            (o["paused"] as? JsonPrimitive)?.booleanOrNull ?: false,
            (o["by"] as? JsonPrimitive)?.contentOrNull ?: "",
            (o["why"] as? JsonPrimitive)?.contentOrNull ?: "",
            (o["pending"] as? JsonPrimitive)?.contentOrNull ?: ""
        )
    }

    fun save(prefs: SharedPreferences, cp: Cp) {
        prefs.edit().putString(KEY, toJson(cp)).apply()
    }

    /** 读出还没做完的任务；太旧（3 天）的自动丢掉。 */
    fun load(prefs: SharedPreferences): Cp? {
        val cp = try { prefs.getString(KEY, null)?.let { parse(it) } } catch (e: Exception) { null } ?: return null
        if (isStale(cp, System.currentTimeMillis())) {
            clear(prefs)
            return null
        }
        return cp
    }

    fun clear(prefs: SharedPreferences) {
        // 任务板跟断点一起走：断点没了（做完、停止、放弃、过期），它也没有用了
        prefs.edit().remove(KEY).remove("task_board").apply()
    }
}
