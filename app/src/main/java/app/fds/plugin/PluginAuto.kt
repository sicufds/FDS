package app.fds.plugin

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.fds.FdsApp
import kotlinx.serialization.json.*

/**
 * 插件自动启动：用户给某个插件选好应用，打开这些应用时它自己运行。
 * 只能由用户在插件页里打开；安装包里没有这一项，插件和智能体都改不了。权限不变，该问的照样问。
 */
internal object PluginAuto {
    /** leave：离开这些应用就停下。 */
    data class Rule(val apps: Set<String>, val leave: Boolean = true)
    private const val KEY = "plugin_auto"
    private fun prefs(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    fun decode(raw: String?): Map<String, Rule> = try { Json.parseToJsonElement(raw ?: "{}").jsonObject.mapValues { (_, v) -> val r = v.jsonObject; Rule(r.getValue("apps").jsonArray.map { it.jsonPrimitive.content }.toSet(), r.getValue("leave").jsonPrimitive.boolean) } } catch (_: Exception) { emptyMap() }
    fun encode(m: Map<String, Rule>): String = buildJsonObject { for ((id, r) in m) put(id, buildJsonObject { put("apps", JsonArray(r.apps.sorted().map { JsonPrimitive(it) })); put("leave", r.leave) }) }.toString()

    @Volatile private var rules: Map<String, Rule>? = null
    private fun all(c: Context) = rules ?: decode(prefs(c).getString(KEY, null)).also { rules = it }
    fun get(c: Context, id: String): Rule? = all(c)[id]
    @Synchronized fun put(c: Context, id: String, r: Rule?) { val m = all(c).toMutableMap(); if (r == null || r.apps.isEmpty()) m.remove(id) else m[id] = r; prefs(c).edit().putString(KEY, encode(m)).commit(); rules = m }
    @Synchronized internal fun reload() { rules = null; front = ""; started.clear() }

    /** 换到前面的应用该让谁开始。同一个应用里不会反复开始：用户停掉之后，要离开再回来才会再开。 */
    fun pick(rules: Map<String, Rule>, was: String, now: String): List<String> = rules.filterValues { now in it.apps && was !in it.apps }.keys.toList()

    private val ui by lazy { Handler(Looper.getMainLooper()) }
    private var front = ""
    /** 由它自动开始、现在还在跑的。 */
    private val started = HashSet<String>()

    /** 无障碍服务说前面的窗口可能换了。只在界面线程调用。look：现在真正在前面的应用；认不出返回空。 */
    fun changed(c: Context, look: () -> String?) {
        if (all(c).isEmpty()) return
        // 切换动画里会来好几次，等它停下再看
        ui.removeCallbacksAndMessages(this); ui.postAtTime({ look()?.let { settle(c.applicationContext, it) } }, this, android.os.SystemClock.uptimeMillis() + 500)
    }
    private fun settle(c: Context, app: String) {
        // 通知栏、FDS 自己的页面不算离开
        if (app == front || app == c.packageName || app == "com.android.systemui") return
        val was = front; front = app; val m = all(c); val runner = (c as FdsApp).runner
        started.retainAll(PluginConsole.live.toSet()); val left = started.filter { m[it]?.leave == true && app !in m.getValue(it).apps }
        if (left.isNotEmpty()) { left.forEach(runner.plugins::stop); started.removeAll(left.toSet()); if (PluginConsole.live.all { it in left }) PluginFloatService.dismiss() }
        if (runner.taskBusy) return
        for (id in pick(m, was, app)) if (id !in PluginConsole.live && Plugins.get(c, id) != null && PluginFloatService.auto(c, id)) started.add(id)
    }
}
