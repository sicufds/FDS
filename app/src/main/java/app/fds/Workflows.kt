package app.fds

import android.content.Context
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** 工作流模板：一串纯文字步骤，一键交给 AI 按顺序做。所有角色共用。可选“每天定时”（后台只读）。 */
data class Workflow(val name: String, val steps: List<String>, val hour: Int = -1, val minute: Int = 0, val schedId: Int = 0)

object Workflows {
    const val MAX = 20
    const val SCHED_TAG = "【工作流】"

    fun file(c: Context) = File(c.applicationContext.filesDir, "workflows.json")

    fun load(c: Context): List<Workflow> = try {
        parse(file(c).takeIf { it.exists() }?.readText() ?: "[]")
    } catch (e: Exception) { emptyList() }

    fun parse(text: String): List<Workflow> =
        (Json.parseToJsonElement(text) as JsonArray).mapNotNull {
            val o = it as? JsonObject ?: return@mapNotNull null
            val name = (o["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val steps = ((o["steps"] as? JsonArray) ?: JsonArray(emptyList())).mapNotNull { s -> (s as? JsonPrimitive)?.contentOrNull?.trim() }.filter { s -> s.isNotEmpty() }
            if (name.isEmpty() || steps.isEmpty()) null else Workflow(
                name, steps,
                (o["h"] as? JsonPrimitive)?.intOrNull ?: -1,
                (o["m"] as? JsonPrimitive)?.intOrNull ?: 0,
                (o["sid"] as? JsonPrimitive)?.intOrNull ?: 0
            )
        }

    fun toJson(list: List<Workflow>): String = JsonArray(list.map {
        buildJsonObject {
            put("name", it.name)
            put("steps", JsonArray(it.steps.map { s -> JsonPrimitive(s) }))
            put("h", it.hour); put("m", it.minute); put("sid", it.schedId)
        }
    }).toString()

    private fun write(c: Context, list: List<Workflow>) { SafeWrite.text(file(c), toJson(list)) }

    /** 把用户一段文字拆成步骤：按行拆，去掉开头的编号和符号。 */
    fun splitSteps(text: String): List<String> =
        text.lines().map { it.trim().replace(Regex("^(\\d+[.、)）]|[-•·*])\\s*"), "").trim() }.filter { it.isNotEmpty() }
    /** 一个模板最多几步。超过时提示用户，不悄悄去掉后面的。 */
    const val STEPS = 30

    fun toPrompt(w: Workflow): String =
        "请按顺序完成工作流《${w.name}》的每一步，做完一步再做下一步：\n" +
            w.steps.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n") +
            "\n\n【进度与汇总】每开始一步调用 workflow（action=step, index=步骤编号, status=doing），做完调用 workflow（action=step, index, status=done 或 failed, note=一句话结果）。" +
            "全部做完后调用 workflow（action=finish, summary=给用户的汇总，不超过 300 字，直接写结果和要点）。" +
            "汇总会自动变成一条通知发给用户，并显示在「定时任务」页里，所以不需要再找工具“发送通知”。"

    /** 定时用的短文本（定时任务文本最长 200 字）。 */
    fun schedText(w: Workflow): String = SCHED_TAG + w.name + "：" + w.steps.joinToString("；")

    /** 编辑页填的时间：空 = 不定时（-1），写错 = null。分钟写错以前会当成整点。 */
    fun time(text: String): Pair<Int, Int>? {
        if (text.isBlank()) return -1 to 0
        val m = Regex("""(\d{1,2})[:：](\d{2})""").matchEntire(text.trim()) ?: return null
        val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
        return if (h > 23 || mi > 59) null else h to mi
    }

    /** 这个名字是不是已经被另一个模板用了。self 是正在编辑的那个，新建时为空。 */
    fun taken(list: List<Workflow>, name: String, self: String?): Boolean = name != self && list.any { it.name == name }

    /** 保存（同名覆盖）；处理定时。返回错误文字或 null。 */
    fun save(c: Context, w0: Workflow): String? {
        val list = load(c).toMutableList()
        val old = list.firstOrNull { it.name == w0.name }
        if (old == null && list.size >= MAX) return "模板过多（最多 $MAX 个）"
        if (old != null && old.schedId != 0) try { Sched.remove(c, old.schedId) } catch (e: Throwable) { }
        var w = w0.copy(schedId = 0)
        if (w.hour in 0..23) {
            val id = Sched.add(c, w.hour, w.minute, true, schedText(w))
            if (id == null) { w = w.copy(hour = -1) } else w = w.copy(schedId = id)
        }
        list.removeAll { it.name == w.name }
        list.add(w)
        write(c, list)
        return if (w0.hour in 0..23 && w.schedId == 0) "模板已保存，但定时设置失败（定时任务已满或时间无效）" else null
    }

    fun delete(c: Context, name: String): Boolean {
        val list = load(c).toMutableList()
        val w = list.firstOrNull { it.name == name } ?: return false
        if (w.schedId != 0) try { Sched.remove(c, w.schedId) } catch (e: Throwable) { }
        list.remove(w)
        write(c, list)
        return true
    }

    fun find(c: Context, key: String): Workflow? =
        load(c).let { l -> l.firstOrNull { it.name == key } ?: l.firstOrNull { key.isNotEmpty() && it.name.contains(key) } }

    val EXAMPLE = Workflow("每天早上整理信息", listOf("查询天气", "查询日程", "整理重要新闻", "生成今日摘要"))
}
