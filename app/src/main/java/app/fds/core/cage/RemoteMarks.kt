package app.fds.core.cage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 结果从一台手机交到另一台时带的数据标记（docs/DEVICE-LINK.md 第 8 节）。 */
internal object RemoteMarks {
    val ALL: Set<Holds> = Holds.values().toSet()
    /** 有这两种之一，再往外送就要问本人。 */
    val PRIVATE = setOf(Holds.NOTIFICATION, Holds.PERSONAL)

    /** 控制端读标记。没有标记、有不认识的标记，都按什么都可能有处理。 */
    fun read(names: List<String>?): Set<Holds> = names?.map { n -> Holds.values().firstOrNull { it.name == n } ?: return ALL }?.toSet() ?: ALL
    fun read(data: JsonObject): Set<Holds> =
        read((data["holds"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return ALL })

    /**
     * 被控端给一步的结果打标记，由工具的登记和当时的画面决定，不看结果里写了什么。
     * visible：画面里有没有露出通知，判断不了传 true。没做成的步骤只带回原因，不带内容。
     */
    fun of(id: String, e: ToolEffect?, visible: Boolean, ok: Boolean): Set<Holds> = when {
        e == null -> ALL
        !ok -> e.holds - PRIVATE
        visible || id !in ToolEffects.ONLY_IF_VISIBLE -> e.holds
        // 任务结果登记为「确定没用过通知和个人信息」时，两种都去掉
        id == "fds.task_result" -> e.holds - PRIVATE
        else -> e.holds - Holds.NOTIFICATION
    }
}
