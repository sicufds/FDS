package app.fds.core.runtime

/**
 * 执行契约：用户看到的是哪一份方案，执行时就只能做这份方案声明过的事。
 * 方案外的工具、超出调用次数或时间，一律拒绝（模型想多做，得交一份新方案重新给人看）。
 * 这是「任何智能都不能自行授予自己权力」在一次任务里的落地。
 * 它只会收紧：契约允许的动作，仍然要过硬禁令、批准和备份。
 */
class Contract(
    val fingerprint: String,
    val allowed: Set<String>,
    val maxCalls: Int,
    val deadlineMs: Long,
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    var calls = 0
        private set

    /** 这次调用能不能做：能就返回 null 并计数，不能就返回原因。 */
    fun check(toolId: String): String? {
        if (toolId !in allowed) return "方案里没有声明要用 $toolId（要用就在新方案的 tools 里写上，重新给用户看）"
        if (calls >= maxCalls) return "超出这份方案的调用次数上限（$maxCalls 次）"
        if (now() > deadlineMs) return "超出这份方案的时间上限"
        calls++
        return null
    }

    companion object {
        /** 脚本本身用的工具（在工作区沙盒里运行，改文件前由内核备份）。 */
        val SCRIPT_BASE = setOf("code.exec", "code.phone")
        val PLAN_BASE = setOf("screen.read")

        fun of(e: Envelope, known: Set<String>, seconds: Int = 600, now: () -> Long = { System.currentTimeMillis() }): Contract {
            val tools: Set<String> = when (e.kind) {
                "script" -> SCRIPT_BASE + e.tools
                // 计划失败时 FDS 自己要看一眼屏幕报告现场（只读）
                "plan" -> Envelopes.stepTools(e.steps) + e.tools + PLAN_BASE
                else -> emptySet()
            }.filter { it in known || it in SCRIPT_BASE }.toSet()
            val calls = when (e.kind) {
                "script" -> 1 + 60 * e.tools.size.coerceAtMost(5)
                "plan" -> (e.steps.toString().length / 20).coerceIn(20, 200)
                else -> 0
            }
            return Contract(Envelopes.fingerprint(e), tools, calls, now() + seconds * 1000L, now)
        }
    }
}
