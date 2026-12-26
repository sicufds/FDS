package app.fds

/**
 * 任务控制台的数据：把 AI 运行过程中的事件整理成“目标 / 方案 / 正在做 / 等你确认 / 最近步骤 / 出错”。
 * 数据来自 AgentRunner 已有的进度事件，不额外调用 AI，不花 token。只存在内存里，FDS 被关掉就没了（断点另有记录）。
 */
object TaskConsole {
    class Item(val time: Long, val kind: String, val tool: String, val text: String)

    class Snap(
        val goal: String,
        val plan: String,
        val by: String,
        val current: Item?,
        val pending: Item?,
        val recent: List<Item>,
        val errors: Int,
        val finished: Boolean,
        val result: String,
        val stage: String = "",
        val waiting: String = "",
        val waitSince: Long = 0L,
        val problem: String = "",
        val partial: String = ""
    )

    private const val KEEP = 40
    private val lock = Any()
    private val items = ArrayList<Item>()
    private var goal = ""
    private var plan = ""
    private var by = ""
    private var current: Item? = null
    private var pending: Item? = null
    private var finished = false
    private var result = ""
    private var stage = ""
    private var waiting = ""
    private var waitSince = 0L
    private var problem = ""
    private var partial = ""

    /** 1.9.12：她边做边跟用户汇报的话（对话页实时一条条显示）。 */
    private val thoughts = ArrayList<String>()

    fun addThought(text: String) = synchronized(lock) {
        val t = text.trim()
        if (t.isNotEmpty() && thoughts.lastOrNull() != t) { thoughts.add(t.take(300)); while (thoughts.size > 30) thoughts.removeAt(0) }
    }

    fun thoughts(): List<String> = synchronized(lock) { thoughts.toList() }
    /** 只有正好是这个任务的才给。这里只记最近一个任务，换到别的智能体的聊天时，不能把上一个做的事显示在它下面。 */
    fun thoughts(task: String): List<String> = synchronized(lock) { if (goal.isNotEmpty() && goal == task.trim().take(300)) thoughts.toList() else emptyList() }

    fun begin(task: String) {
        synchronized(lock) {
            if (!task.startsWith(Checkpoint.RESUME_TAG)) { thoughts.clear(); try { AutoReport.reset() } catch (e: Throwable) { } }
            partial = ""
            if (task.startsWith(Checkpoint.RESUME_TAG)) {
                // 恢复或接力：目标不变，只记一笔
                items.add(Item(System.currentTimeMillis(), "note", "", if (task.contains("【任务接力】")) "换了一个 AI 接着做" else "从断点继续"))
            } else {
                items.clear()
                goal = task.trim().take(300)
                plan = ""
            }
            current = null
            pending = null
            finished = false
            result = ""
            stage = ""
            waiting = ""
            waitSince = 0L
            problem = ""
        }
    }

    /** 任务中途改了目标：旧步骤保留，方案标成“改目标前的”。 */
    fun changeGoal(newGoal: String) = synchronized(lock) {
        goal = newGoal.trim().take(300)
        if (plan.isNotEmpty() && !plan.startsWith("（改目标前的方案）")) plan = "（改目标前的方案）\n" + plan
        add(Item(System.currentTimeMillis(), "note", "", "目标改为：" + goal.take(60)))
    }

    fun appendPlan(line: String) = synchronized(lock) { plan = (if (plan.isEmpty()) line else plan + "\n" + line).take(1500) }

    fun setStage(text: String) = synchronized(lock) { stage = text }

    /** 正在等哪个 AI 回复（label 为空表示没在等）。界面据此显示“已等 N 秒”，不再写死“思考中”。 */
    fun setWait(label: String?) = synchronized(lock) {
        // 开始等新一步时才清掉上一段；等完不清，免得最后的回答在对话页上闪一下又消失
        if (label != null) partial = ""
        if (label == null) { waiting = ""; waitSince = 0L } else { waiting = label; waitSince = System.currentTimeMillis() }
    }

    /** 出了问题（余额不足、连不上、重试中……）：一直显示，直到下一次成功收到回复或新任务开始。 */
    fun setProblem(text: String) = synchronized(lock) { problem = text.trim().take(300) }

    /** AI 正在写的文字（流式，只保留末尾一段），一步结束就清掉。 */
    fun setPartial(text: String) = synchronized(lock) { partial = text }

    fun clearProblem() = synchronized(lock) { problem = "" }

    fun setBy(name: String) = synchronized(lock) { by = name }

    fun setPlan(text: String) = synchronized(lock) { plan = text.trim().take(1500) }

    fun finish(text: String) = synchronized(lock) {
        finished = true
        result = text.trim().take(300)
        current = null
        pending = null
        stage = ""
        waiting = ""
        waitSince = 0L
    }

    /** 进度事件的几种固定写法见 AgentLoop：“AI 请求：id 参数”“等待你批准：…”“id → 结果”。 */
    fun feed(line: String) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            when {
                line.startsWith("AI 请求：") -> {
                    val rest = line.removePrefix("AI 请求：")
                    val id = rest.substringBefore(' ')
                    val it = Item(now, "req", id, rest.substringAfter(' ', "").take(120))
                    current = it
                    add(it)
                }
                line.startsWith("等待你批准：") -> {
                    val it = Item(now, "wait", current?.tool ?: "", line.removePrefix("等待你批准：").take(200))
                    pending = it
                    add(it)
                }
                line.contains(" → ") && !line.startsWith("AI ") -> {
                    val id = line.substringBefore(" → ")
                    val out = line.substringAfter(" → ")
                    val bad = out.startsWith("失败") || out.startsWith("已拒绝")
                    add(Item(now, if (bad) "err" else "ok", id, out.take(160)))
                    current = null
                    pending = null
                }
                else -> add(Item(now, "note", "", line.take(160)))
            }
        }
    }

    private fun add(it: Item) {
        items.add(it)
        while (items.size > KEEP) items.removeAt(0)
    }

    fun snapshot(): Snap = synchronized(lock) {
        Snap(goal, plan, by, current, pending, items.toList(), items.count { it.kind == "err" }, finished, result, stage, waiting, waitSince, problem, partial)
    }
}
