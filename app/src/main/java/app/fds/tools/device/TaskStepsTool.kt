package app.fds.tools.device

import android.content.Context
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** 步骤清单的纯逻辑（方便单元测试）。状态：todo / doing / done / fail。 */
object StepList {
    /** from：开始做的时刻（毫秒，0 = 不知道）；took：做完用了多少秒（-1 = 不知道，不编造）。 */
    class Step(val text: String, val state: String = "todo", val note: String = "", val from: Long = 0, val end: Long = 0) {
        val took: Long get() = if (from in 1..end) (end - from) / 1000 else -1
    }

    fun render(steps: List<Step>): String = steps.mapIndexed { i, s ->
        val mark = when (s.state) { "done" -> "✅"; "doing" -> "▶"; "fail" -> "⚠"; else -> "⬜" }
        mark + " " + (i + 1) + ". " + s.text + (if (s.note.isNotEmpty()) "（" + s.note + "）" else "")
    }.joinToString("\n")

    fun next(steps: List<Step>): Int = steps.indexOfFirst { it.state != "done" }

    fun toJson(steps: List<Step>): String = buildJsonArray {
        for (s in steps) add(buildJsonObject { put("t", s.text); put("s", s.state); put("n", s.note); if (s.from > 0) put("a", s.from); if (s.end > 0) put("b", s.end) })
    }.toString()

    fun fromJson(text: String?): List<Step> = try {
        (Json.parseToJsonElement(text ?: "[]") as JsonArray).mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            fun g(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull ?: ""
            Step(g("t"), g("s").ifEmpty { "todo" }, g("n"), g("a").toLongOrNull() ?: 0, g("b").toLongOrNull() ?: 0)
        }
    } catch (e: Exception) { emptyList() }

    /** now = 0 时不记时间。AI 常常跳过「开始」直接标完成，这时从上一步做完（或列出清单）那一刻算起。 */
    fun mark(steps: List<Step>, n: Int, state: String, note: String, now: Long = 0): List<Step> =
        steps.mapIndexed { i, s ->
            when {
                i == n - 1 && now > 0 && state == "doing" -> Step(s.text, state, note.take(200), now)
                i == n - 1 && now > 0 -> Step(s.text, state, note.take(200), if (s.state == "doing" && s.from > 0) s.from else maxOf(steps.maxOf { it.end }, steps[0].from), now)
                i == n - 1 -> Step(s.text, state, note.take(200))
                state == "doing" && s.state == "doing" -> Step(s.text, "todo", s.note)
                else -> s
            }
        }
}

/**
 * task.steps：长任务、照文档办事时的步骤清单。每一步做完、亲眼确认后才打勾；
 * 清单存在手机里，任务被打断或用户说“继续”时，AI 先看清单，从没做完的那步接着做。
 */
class TaskStepsTool(context: Context) : Tool {
    private val prefs = context.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    override val descriptor = ToolDescriptor(
        id = "task.steps", version = 1, name = "步骤清单",
        description = "长任务（超过 3 步）或照着文档做事时用的步骤清单，用户能实时看到。op：set=开始时列出全部步骤（steps，每步写“做什么 → 做完应看到什么”）；" +
            "doing=开始做第 n 步；done=第 n 步已完成（note 写你在屏幕上看到的证据，没亲眼确认不能标 done）；fail=第 n 步失败（note 写原因）；show=看清单和下一步。" +
            "任务被打断后恢复、或用户说“继续”时，先 show，从第一个没完成的步骤接着做，已完成的不要重做。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("op", buildJsonObject { put("type", "string"); put("enum", buildJsonArray { add("set"); add("doing"); add("done"); add("fail"); add("show") }) })
                put("steps", buildJsonObject { put("type", "array"); put("maxItems", 30); put("items", buildJsonObject { put("type", "string"); put("maxLength", 160) }) })
                put("n", buildJsonObject { put("type", "integer"); put("minimum", 1) })
                put("note", buildJsonObject { put("type", "string"); put("maxLength", 200) })
            })
            put("required", buildJsonArray { add("op") })
            put("additionalProperties", false)
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 5_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String {
        val op = (arguments["op"] as? JsonPrimitive)?.contentOrNull ?: ""
        val n = (arguments["n"] as? JsonPrimitive)?.contentOrNull ?: ""
        return when (op) {
            "set" -> "列出步骤清单"
            "doing" -> "开始第 $n 步"
            "done" -> "第 $n 步完成"
            "fail" -> "第 $n 步失败"
            else -> "查看步骤清单"
        }
    }

    override fun execute(arguments: JsonObject): JsonObject {
        val op = (arguments["op"] as? JsonPrimitive)?.contentOrNull ?: "show"
        var steps = StepList.fromJson(prefs.getString(KEY, null))
        when (op) {
            "set" -> {
                val list = (arguments["steps"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } } ?: emptyList()
                if (list.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "steps 不能为空")
                val now = System.currentTimeMillis()
                steps = list.take(30).mapIndexed { i, t -> StepList.Step(t.take(160), from = if (i == 0) now else 0) }
            }
            "doing", "done", "fail" -> {
                val n = (arguments["n"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                    ?: throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "要给 n（第几步）")
                if (n < 1 || n > steps.size) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "没有第 $n 步，先 show 看看清单")
                val note = (arguments["note"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                if (op == "done" && note.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "标完成要在 note 里写你在屏幕上看到的证据")
                steps = StepList.mark(steps, n, op, note, System.currentTimeMillis())
            }
        }
        prefs.edit().putString(KEY, StepList.toJson(steps)).apply()
        val text = StepList.render(steps)
        try { app.fds.TaskConsole.setPlan(text) } catch (e: Throwable) { }
        val next = StepList.next(steps)
        return buildJsonObject {
            // 1.9.103：只有 set / show 才回整份清单；标记进度时只回进度和下一步，省得每次重复一大段
            if (op == "set" || op == "show") put("checklist", text.ifEmpty { "（还没有清单）" })
            put("done", steps.count { it.state == "done" })
            put("total", steps.size)
            put("next", if (steps.isEmpty()) "还没有清单" else if (next < 0) "全部完成" else "第 " + (next + 1) + " 步：" + steps[next].text)
        }
    }

    companion object { const val KEY = "task_steps" }
}
