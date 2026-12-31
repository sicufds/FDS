package app.fds.core.cage

import app.fds.core.cage.CageNetworkPolicy.Effect
import app.fds.core.cage.CageNetworkPolicy.Level
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** 权限类别，见 docs/FDS-CAGE.md 第 2 节。REQUEST = 只能申请，不能授予。FORBIDDEN = 任何级别都不提供。 */
enum class Cls { A, B, C1, C2, D1, D2, E1, E2, E3, E4, F, P1, P2, REQUEST, FORBIDDEN }

/** 结果或中间产物里可能带有的数据，决定交付时还要查什么。 */
internal enum class Holds { NOTIFICATION, PERSONAL, SCREEN, FILE, WEB }

/** 结果交给谁。由 Core 按可信上下文判断，不接受工具或模型自报。 */
internal enum class Recipient { ON_DEVICE, OWN_CLOUD_MODEL, EXTERNAL_AGENT, THIRD_PARTY }

/**
 * 一次调用的全部效果。每一项都要通过；main 只用于展示。
 * delegates：会产生后续步骤，本身通过不代表后续步骤通过，每一步重新判断。
 * userAccount：会用到用户本人的登录身份，不属于 E4，不能用 E4 特授代替。
 * accountService：需要 E4；账号名必须由可信代码补全，补不全就拒绝。
 * touchesFds：可能改动 FDS 自身，Core 必须另行核对对象。
 */
internal data class ToolEffect(
    val main: Cls,
    val classes: Set<Cls>,
    val network: Set<Effect> = emptySet(),
    val holds: Set<Holds> = emptySet(),
    val delegates: Boolean = false,
    val userAccount: Boolean = false,
    val accountService: String? = null,
    val touchesFds: Boolean = false
)

/** 每个工具的效果登记在 core/tool/ToolBook.kt，这里只负责按参数取出来，和各级别怎么处理。 */
internal object ToolEffects {
    /** 不能当作隔离代码直接放行：Python 和 FDS 用同一个系统身份，code.run 还能指定手机里的文件。 */
    val UNISOLATED = setOf("code.run", "code.exec")

    /** 取一个参数给 [of] 用。 */
    fun arg(id: String, a: JsonObject, k: String): String = if (k == app.fds.core.tool.ToolBook.PHONE_INPUTS) (if (app.fds.core.pytask.PyTasks.phoneSources(id, a).isEmpty()) "none" else "some") else (a[k] as? JsonPrimitive)?.let { if (it is kotlinx.serialization.json.JsonNull) "" else it.content }.orEmpty()

    /** 统一入口：执行前已改写成具体工具；以原名到达 Core 时按未知处理。 */
    val ROUTED = setOf("file.read", "file.write", "file.edit", "file.list", "file.op", "memory")

    val ids: Set<String> get() = app.fds.core.tool.ToolBook.ids

    /**
     * arg 只用于读取已解析的参数；类别由登记的规则推导，不采用模型自报的类别。
     * 没登记的工具返回 null，调用方必须拒绝。
     */
    fun of(id: String, arg: (String) -> String): ToolEffect? = app.fds.core.tool.ToolBook[id]?.let { it.rule?.invoke(it.effect, arg) ?: it.effect }

    /** 只有画面里真的露出通知（通知栏、横幅、锁屏通知）时才含通知内容的工具。 */
    internal val ONLY_IF_VISIBLE = setOf("screen.read", "screen.elements", "screen.read_image", "screen.capture", "screen.wait_for", "screen.wait_text",
        "fds.task_result", "remote.run", "plugin.run", "plugin.result", "plugin.call")

    /** 自己不产出屏幕内容，里面每一步都单独经过交付检查。 */
    private val CHECKED_PER_STEP = setOf("plan.run", "code.phone")

    /**
     * 结果交付前要再查的网络效果。
     * 创始人 2026-12-22 决定：通知内容交给云端算外发，没有权限的云端智能体无权获得具体内容；
     * 外发分两档：交给智能体自己的云端服务商（或已配对的外部智能体），与发给其他人或其他服务。
     * notificationVisible：取得结果的那一刻画面里是否露出通知，由 Core 按实际窗口判断；判断不了时传 true。
     */
    fun delivery(id: String, e: ToolEffect, to: Recipient, notificationVisible: Boolean = true): Set<Effect> = when {
        Holds.NOTIFICATION !in e.holds || to == Recipient.ON_DEVICE -> emptySet()
        id in CHECKED_PER_STEP || (id in ONLY_IF_VISIBLE && !notificationVisible) -> emptySet()
        to == Recipient.THIRD_PARTY -> setOf(Effect.FORWARD_NOTIFICATION)
        else -> setOf(Effect.FORWARD_TO_PROVIDER)
    }

    /**
     * 未获准外发时交付的替代结果：只说明有几条通知，不含应用名、标题和正文；其他工具整份不交付。
     * 不给智能体弹窗，也不提示它去申请。
     */
    fun withheld(id: String, result: JsonObject): JsonObject = buildJsonObject {
        if (id == "notifications.read") (result["count"] as? JsonPrimitive)?.intOrNull?.let { put("count", it) }
        if (id == "remote.run") for (k in listOf("device", "state", "partial")) result[k]?.let { put(k, it) }
        if (id.startsWith("plugin.")) for (k in listOf("plugin", "state")) result[k]?.let { put(k, it) }
        put("withheld", true)
        put("note", if (id.startsWith("screen.")) "画面里露出了通知，或无法确认没有通知，这次的内容没有交给你。请先 screen.back 收起通知栏，或等几秒横幅消失后再读一次。"
            else if (id in setOf("contacts.find", "calendar.query", "clipboard.read")) "当前权限不允许把这些个人信息交给你，不要换其他方式读取。"
            else if (id == "remote.run") "那台手机已处理完这一步，不要重做。结果里有通知或个人信息，或那台手机没有说明有没有（两台都更新到最新的 FDS 就会说明），本机没有允许把它们交给你，所以没有给你。用户可以在那台手机上直接看。"
            else if (id.startsWith("plugin.")) "插件运行的这段时间里读过通知或个人信息，输出没有交给你，不要重新运行。用户可以在插件页里直接看。"
            else if (id == "fds.task_result") "这个任务用到了通知或个人信息，结果没有交给你。用户可以在手机上直接看。"
            else "通知内容未获准交给云端，不要弹窗申请或换其他方式读取。用户需要时，可以告诉他：FDS 设置 → AI 权限 → 权限管理 → 选这个智能体 → 通知，由他本人开启。")
    }

    /** 第 3 节的级别表。LISTED：对象在用户名单内直接，否则询问。SPECIAL：交给 CageNetworkPolicy。 */
    enum class Rule { DIRECT, LISTED, ASK, SPECIAL, DENY }

    fun rule(level: Level, c: Cls): Rule {
        if (level == Level.CHAT || c == Cls.FORBIDDEN) return Rule.DENY
        return when (c) {
            Cls.A, Cls.D1, Cls.E1, Cls.P1, Cls.REQUEST -> Rule.DIRECT
            Cls.E3, Cls.E4 -> Rule.SPECIAL
            Cls.C1 -> if (level == Level.Z) Rule.ASK else Rule.DIRECT
            Cls.C2 -> when (level) { Level.Z -> Rule.DENY; Level.G -> Rule.ASK; else -> Rule.DIRECT }
            Cls.P2 -> if (level < Level.T) Rule.ASK else Rule.DIRECT
            Cls.B, Cls.D2, Cls.E2, Cls.F -> when (level) { Level.Z -> Rule.ASK; Level.G -> Rule.LISTED; else -> Rule.DIRECT }
            Cls.FORBIDDEN -> Rule.DENY
        }
    }

    /** 多个效果合并：任何一项拒绝就整步拒绝，其余原样返回，由 Core 合并询问范围。 */
    fun rules(level: Level, e: ToolEffect): Map<Cls, Rule>? =
        e.classes.associateWith { rule(level, it) }.takeIf { Rule.DENY !in it.values }
}
