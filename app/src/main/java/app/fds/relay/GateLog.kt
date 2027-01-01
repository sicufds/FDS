package app.fds.relay

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.9.95 安全闸拦截记录：每次拦下什么、为什么拦，都留一条，在行动页的「记录」能查。
 * 拦对了能放心，拦错了能发现（比如以前见到「余额」二字就拦）。只留最近 30 条。
 */
object GateLog {
    data class Item(val time: Long, val tool: String, val what: String, val why: String)
    private const val KEY = "gate_log"
    private fun prefs(c: Context) = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    fun add(c: Context, tool: String, what: String, why: String) = try {
        val a = JSONArray(prefs(c).getString(KEY, "[]"))
        a.put(JSONObject().put("t", System.currentTimeMillis()).put("tool", tool).put("what", what.take(120)).put("why", why.take(120)))
        val keep = JSONArray()
        for (i in maxOf(0, a.length() - 30) until a.length()) keep.put(a.get(i))
        prefs(c).edit().putString(KEY, keep.toString()).apply()
    } catch (e: Exception) { }

    fun list(c: Context): List<Item> = try {
        val a = JSONArray(prefs(c).getString(KEY, "[]"))
        (0 until a.length()).map { val o = a.getJSONObject(it); Item(o.optLong("t"), o.optString("tool"), o.optString("what"), o.optString("why")) }.reversed()
    } catch (e: Exception) { emptyList() }

    fun clear(c: Context) { prefs(c).edit().remove(KEY).apply() }
}
