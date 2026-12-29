package app.fds.team

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** 任务板上的一个阶段：谁（角色 + 用的 AI）、做到哪（running / done / skipped / failed）、一句摘要。 */
data class Stage(val role: String, val ai: String, val status: String, val summary: String = "")

/**
 * 任务板：多个 AI 分工时共享的“交接单”。由 FDS 自己记，不靠某个 AI 来写，
 * 所以任何一个 AI 中途断了，下一个照样能从这里接着做。
 */
data class Board(
    val goal: String,
    val stages: List<Stage>,
    val steps: List<String> = emptyList(),
    val draft: String = "",
    val final: String = "",
    /** 研究角色查到的资料；中断后恢复时直接用，不用重新查。 */
    val research: String = "",
    /** 主管的决定：润色要不要用（"yes" / "no"），空 = 没有主管的安排。 */
    val polish: String = ""
)

object TaskBoardLogic {
    const val POLISH_SYSTEM =
        "你是团队中的「润色」角色。另一个 AI 已替用户做完了任务，你不能用任何工具，只负责把最后要给用户看的回复整理好。" +
            "规则：1) 事实、数字、文件名、结果一律保持原样，不添加没做过的事，不承诺没发生的操作；" +
            "2) 语言通顺、简短、友好，用中文；3) 如果原回复和“已完成的步骤”矛盾（说做了但步骤里没有，或步骤失败了却说成功），" +
            "照实改正，并在最后另起一行写“核对：”加一句说明；4) 只输出整理后的最终回复，不要解释你做了什么。"

    const val RESEARCH_SYSTEM =
        "你是团队中的「研究」角色。另一个 AI 马上要替用户做一件事，你的工作是先联网查好需要的资料交给它。你只能联网搜索和计算，不能操作手机，也不要替它做事。" +
            "规则：1) 只查和任务直接相关的资料，最多查几次就停；2) 输出不超过 600 字的要点，每条后面写来源网站名；" +
            "3) 查不到或不确定就直说“没查到”，不要编；4) 不要写执行步骤，只给资料和事实。"

    /** 主管的安排：research 为空 = 不用研究；polish = 要不要润色。 */
    data class TeamPlan(val research: String, val polish: Boolean)

    fun supervisorSystem(researchOn: Boolean, polishOn: Boolean): String =
        "你是团队中的「主管」。用户交给 AI 一个任务，团队里有这些角色可以选用：" +
            (if (researchOn) "研究（联网查资料）" else "（研究：不可用）") + "、" +
            (if (polishOn) "润色（整理并核对最终回复）" else "（润色：不可用）") +
            "。你只负责判断这个任务要不要用它们，不要做任务本身。原则是能不用就不用，省 token：" +
            "纯粹操作手机的简单任务两个都不要；需要最新的、外面的信息才要研究；执行了多步操作、要给用户一份总结时才要润色。" +
            "只输出一行 JSON，不要其他字：{\"research\":\"要先查什么（不用研究就写空字符串）\",\"polish\":true或false}"

    fun supervisorPrompt(task: String): String = "任务：" + task.take(300)

    /** 从主管的回复里取出安排；格式不对返回 null（外面退回用关键词判断）。 */
    fun parsePlan(text: String, researchOn: Boolean, polishOn: Boolean): TeamPlan? {
        val a = text.indexOf('{')
        val b = text.lastIndexOf('}')
        if (a < 0 || b <= a) return null
        return try {
            val o = Json.parseToJsonElement(text.substring(a, b + 1)) as JsonObject
            val r = (o["research"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val pRaw = (o["polish"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()
            if (pRaw != "true" && pRaw != "false") return null
            TeamPlan(if (researchOn) r.take(200) else "", polishOn && pRaw == "true")
        } catch (e: Exception) {
            null
        }
    }

    fun planLine(p: TeamPlan, researchOn: Boolean, polishOn: Boolean): String {
        val parts = ArrayList<String>()
        if (researchOn) parts.add(if (p.research.isNotBlank()) "研究（" + p.research.take(30) + "）" else "研究（跳过）")
        parts.add("执行")
        if (polishOn) parts.add(if (p.polish) "润色" else "润色（跳过）")
        return "团队安排：" + parts.joinToString(" → ")
    }

    // “查”前面是检、核、审、调、复时不算（检查、核查、审查、调查、复查多是在手机上看东西，不是联网查资料）
    private val RESEARCH_RE = Regex("(?<![检核审调复])查|搜|了解|对比|比较|最新|价格|多少钱|资料|攻略|推荐|评测|新闻|天气|汇率|怎么样|有哪些|哪个好|研究")

    /** 要不要先让“研究”角色查资料：任务里有查、搜、对比、最新、价格等词才会，免得每个任务都多花一次。 */
    fun needsResearch(task: String): Boolean = RESEARCH_RE.containsMatchIn(task)

    fun researchPrompt(task: String): String = "用户要 AI 做的事：" + task.take(300) + "\n请联网查好需要的资料，按要点输出。"

    /** 研究结果能不能用：空的、报错的、明说没查到的都不用。 */
    fun usableResearch(r: String): Boolean {
        val t = r.trim()
        if (t.length < 20) return false
        if (t.startsWith("连接 AI 失败") || t.startsWith("发生错误") || t == "已停止") return false
        return true
    }

    /** 用户给角色写的额外要求，接在系统提示后面。 */
    fun withNote(system: String, note: String): String = if (note.isBlank()) system else system + "\n用户对你的额外要求：" + note.trim().take(100)

    fun withStage(b: Board, s: Stage): Board {
        val i = b.stages.indexOfFirst { it.role == s.role }
        return b.copy(stages = if (i < 0) b.stages + s else b.stages.toMutableList().also { it[i] = s })
    }

    /** 给“润色”角色看的内容：只有目标、做过的步骤、原回复，不带完整聊天记录，省 token。 */
    fun polishPrompt(b: Board): String {
        val sb = StringBuilder()
        sb.append("用户的任务：").append(b.goal).append('\n')
        if (b.steps.isNotEmpty()) {
            sb.append("已完成的步骤（执行角色做的）：\n")
            for ((i, s) in b.steps.takeLast(30).withIndex()) sb.append(i + 1).append(". ").append(s).append('\n')
        }
        sb.append("执行角色给用户的原回复：\n").append(b.draft).append("\n\n请输出整理后的最终回复。")
        return sb.toString()
    }

    /** 润色结果能不能用：空的、报错的、短得离谱的都不用，退回原回复。 */
    fun usable(original: String, polished: String): Boolean {
        val p = polished.trim()
        if (p.isEmpty()) return false
        if (p.startsWith("连接 AI 失败") || p.startsWith("发生错误") || p == "已停止") return false
        if (original.length >= 40 && p.length < original.length / 4) return false
        return true
    }

    fun toJson(b: Board): String = buildJsonObject {
        put("goal", b.goal)
        put("draft", b.draft)
        put("final", b.final)
        put("research", b.research)
        put("polish", b.polish)
        put("steps", buildJsonArray { for (s in b.steps) add(JsonPrimitive(s)) })
        put("stages", buildJsonArray {
            for (s in b.stages) add(buildJsonObject { put("role", s.role); put("ai", s.ai); put("status", s.status); put("summary", s.summary) })
        })
    }.toString()

    fun parse(text: String?): Board? {
        if (text.isNullOrBlank()) return null
        return try {
            val o = Json.parseToJsonElement(text) as JsonObject
            fun str(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull ?: ""
            val steps = (o["steps"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
            val stages = (o["stages"] as? JsonArray)?.mapNotNull {
                val so = it as? JsonObject ?: return@mapNotNull null
                fun s2(k: String) = (so[k] as? JsonPrimitive)?.contentOrNull ?: ""
                Stage(s2("role"), s2("ai"), s2("status"), s2("summary"))
            } ?: emptyList()
            Board(str("goal"), stages, steps, str("draft"), str("final"), str("research"), str("polish"))
        } catch (e: Exception) {
            null
        }
    }
}
