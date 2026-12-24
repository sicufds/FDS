package app.fds.core.kernel

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 1.9.125：硬禁令（纲领 v0.2 第 2 节）。对所有入口、所有模式生效——内置 AI、外部 AI、计划、技能、定时任务都走协调器，
 * 协调器在提交时、批准后、执行前一刻各查一次。人工批准和「完全控制」都不能放宽。纯逻辑。
 *
 * 如实说明边界：安卓上 FDS 能确定「点了哪里、输入了什么」，但不一定能确定一次点击在第三方应用里代表什么业务。
 * 这里按文字和应用拦截，是保守的下限，不是语义上的完整保证。
 */
object HardPolicy {
    /** 会对外部世界动手的工具（点屏幕、输入、打开、往外发、手机脚本、计划）。 */
    fun actsOnWorld(toolId: String) = app.fds.relay.TrustGate.actsOnWorld(toolId) || toolId == "plan.run"

    val MONEY = app.fds.relay.TrustGate.MONEY

    private val LEAVE = setOf("screen.back", "screen.nav")

    /** 不可逆或系统级的工具：操作记录写不进去时先停用。 */
    val DANGEROUS get() = app.fds.relay.TrustGate.DANGEROUS

    /** 从参数里取出会真的落到屏幕上的文字（点的字、输入的字、连按的键、网址）。 */
    fun effectText(args: JsonObject): String {
        val sb = StringBuilder()
        for (k in listOf("text", "target", "label", "query", "url", "keys", "value")) {
            when (val v = args[k]) {
                is JsonPrimitive -> v.contentOrNull?.let { sb.append(it).append(' ') }
                is JsonArray -> v.forEach { (it as? JsonPrimitive)?.contentOrNull?.let { s -> sb.append(s).append(' ') } }
                else -> {}
            }
        }
        return sb.toString()
    }

    /**
     * 返回拒绝理由；null = 硬禁令不拦。
     * summary：工具自己对这次动作的描述；foreground：现在前台的应用包名；protectedApp：是不是银行/支付/黑名单应用。
     */
    fun check(
        toolId: String,
        args: JsonObject,
        summary: String,
        readOnly: Boolean,
        foreground: String? = null,
        protectedApp: (String) -> Boolean = { false },
        auditHealthy: Boolean = true,
        selfUi: Boolean = false
    ): String? {
        if (selfUi && !readOnly && listOf("screen.", "root.", "shizuku.").any { toolId.startsWith(it) } && toolId !in LEAVE)
            return "屏幕上正显示 FDS 的权限页面或授权确认，只有用户本人能操作。需要权限请用申请工具说明用途，不要代点。"
        if (!readOnly && actsOnWorld(toolId) && MONEY.containsMatchIn(summary + " " + effectText(args)))
            return "涉及付款、转账、密码或验证码：FDS 一律不替你做（硬禁令，任何模式、任何批准都不能放开）。这一步请你自己来。"
        // 返回、回桌面不拦：让 AI 能离开受保护的应用
        if (!readOnly && toolId.startsWith("screen.") && toolId !in LEAVE && !foreground.isNullOrEmpty() && protectedApp(foreground))
            return "现在在受保护的应用里（银行、支付，或你设的黑名单），FDS 不在这里点和输入。"
        if (!auditHealthy && toolId in DANGEROUS)
            return "操作记录暂时写不进去：删除和系统级操作先停用，免得出了事查不到。"
        return null
    }
}
