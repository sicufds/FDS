package app.fds

import android.content.Context
import app.fds.core.cage.NotificationDelivery
import app.fds.core.cage.NotificationFrame
import app.fds.core.tool.ApprovalMode
import app.fds.core.tool.ErrorCodes
import app.fds.core.tool.RiskLevel
import app.fds.core.tool.Tool
import app.fds.core.tool.ToolDescriptor
import app.fds.core.tool.ToolException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/**
 * 1.9.129：把一件事交给 FDS 里的 AI 去做，和用户在行动页输入一样（同样的批准、拦截、备份），但不用点屏幕。
 * 给远程伙伴跑验收任务用：立刻返回任务号，之后用 fds.task_result 取结果和度量。
 * AI 正在做事时不接（也就是手机里的 AI 不能用它给自己派活）。
 */
object FdsTasks {
    /** clear：这份结果确定不含通知内容。和结果放在同一个不可变对象里，不会张冠李戴，也不会因登记表满了而丢失。 */
    internal class Job(val data: JsonObject, val clear: Boolean)
    internal val jobs = ConcurrentHashMap<String, Job>()
}

class FdsTaskTool(context: Context) : Tool {
    private val appContext = context.applicationContext

    override val descriptor = ToolDescriptor(
        id = "fds.task", version = 1, name = "向 FDS 下达任务",
        description = "把一件事交给 FDS 中的 AI 去做，和用户在行动页输入一样，不用点屏幕。立刻返回 job，用 fds.task_result 取结果。AI 正在忙时会拒绝。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("task", buildJsonObject { put("type", "string"); put("maxLength", 4000) }) })
            put("required", buildJsonArray { add("task") })
        },
        risk = RiskLevel.MEDIUM, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 10_000, readOnly = false
    )

    override fun describeAction(arguments: JsonObject): String =
        "向 FDS 下达任务：" + ((arguments["task"] as? JsonPrimitive)?.contentOrNull ?: "").take(100)

    override fun execute(arguments: JsonObject): JsonObject {
        val task = (arguments["task"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (task.isEmpty()) throw ToolException(ErrorCodes.INVALID_ARGUMENTS, "task 不能为空")
        val app = appContext as? FdsApp ?: throw ToolException(ErrorCodes.EXECUTION_FAILED, "FDS 尚未准备好")
        if (app.runner.running) throw ToolException(ErrorCodes.EXECUTION_FAILED, "AI 正在做另一件事，等它做完再派")
        val id = java.util.UUID.randomUUID().toString().replace("-", "").take(20)
        val t0 = System.currentTimeMillis()
        val seen = NotificationDelivery.delivered.get()
        val events = java.util.Collections.synchronizedList(ArrayList<String>())
        // 运行中只有派活的人自己写的那句话，没有手机上的内容
        FdsTasks.jobs[id] = FdsTasks.Job(buildJsonObject { put("status", "running"); put("task", task.take(200)) }, clear = true)
        val ok = app.runner.start(task, { line -> if (events.size < 400) events.add(line.take(300)) }) { answer ->
            val completed = buildJsonObject {
                put("status", "done")
                put("seconds", (System.currentTimeMillis() - t0) / 1000)
                put("answer", answer.take(4000))
                // 开头和结尾都要：走了哪条路在开头，结果在结尾
                put("events", buildJsonArray { synchronized(events) { (if (events.size <= 100) events else events.take(40) + listOf("…（省略 " + (events.size - 100) + " 条）…") + events.takeLast(60)).forEach { add(it) } } })
            }
            FdsTasks.jobs[id] = FdsTasks.Job(completed, clear = NotificationDelivery.delivered.get() == seen)
        }
        if (!ok) { FdsTasks.jobs.remove(id); throw ToolException(ErrorCodes.EXECUTION_FAILED, "未能开始（AI 正在执行其他任务，或尚未配置）") }
        return buildJsonObject { put("job", id); put("status", "running"); put("next", "用 fds.task_result {job:\"$id\"} 取结果") }
    }
}

class FdsTaskResultTool : Tool {
    override val descriptor = ToolDescriptor(
        id = "fds.task_result", version = 1, name = "获取任务结果",
        description = "取 fds.task 派出去的事做得怎么样：结果、用时、过程。",
        inputSchema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("job", buildJsonObject { put("type", "string"); put("maxLength", 20) }) })
            put("required", buildJsonArray { add("job") })
        },
        risk = RiskLevel.LOW, requiredCapabilities = emptySet(),
        approval = ApprovalMode.NEVER, timeoutMs = 5_000, readOnly = true
    )

    override fun describeAction(arguments: JsonObject): String = "获取已下达任务的结果"

    override fun execute(arguments: JsonObject): JsonObject {
        val id = (arguments["job"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val job = FdsTasks.jobs[id] ?: throw ToolException(ErrorCodes.TARGET_NOT_FOUND, "没有这个任务号")
        return if (job.clear) NotificationFrame.markClear(job.data) else job.data
    }
}
