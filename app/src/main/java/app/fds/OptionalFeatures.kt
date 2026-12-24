package app.fds

import android.content.Context

/**
 * 1.9.189：可选功能的唯一状态。以后做成模块的功能都在这里登记开关。
 * 读：isOn(ctx, id)；改：set(ctx, id, on)；变化通知：listeners（主线程外也会调）。
 * 关掉时：撤排程、工具从模型列表隐藏、工具本身也拒绝执行。协调器的最终拒绝由安全内核补。
 */
object OptionalFeatures {
    data class Feature(val id: String, val name: String, val desc: String, val pref: String, val tools: Set<String>)

    val ALL: List<Feature> = listOf(
        // 1.9.193：陪伴已从主程序去掉，以后做成模块。这里留给之后的可选功能
    )

    val listeners = java.util.concurrent.CopyOnWriteArrayList<(String, Boolean) -> Unit>()

    fun byId(id: String) = ALL.firstOrNull { it.id == id }
    fun isOn(ctx: Context, id: String): Boolean = byId(id)?.let {
        ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).getBoolean(it.pref, false) } ?: false

    fun set(ctx: Context, id: String, on: Boolean) {
        val f = byId(id) ?: return
        ctx.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE).edit().putBoolean(f.pref, on).apply()
        for (l in listeners) try { l(id, on) } catch (e: Throwable) { }
    }

    /** 这个工具属于哪个可选功能；不属于任何可选功能返回 null。 */
    fun featureOf(toolId: String): Feature? = ALL.firstOrNull { toolId in it.tools }

    /** 工具现在能不能用（所属功能关了就不能）。 */
    fun toolAllowed(ctx: Context, toolId: String): Boolean = featureOf(toolId)?.let { isOn(ctx, it.id) } ?: true
}
