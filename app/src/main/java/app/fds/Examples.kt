package app.fds

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 1.9.209：范例对话——你挑出来的「它这样回答就对了」。
 * 和哪家 AI 无关：换模型时靠它把风格校准回来；做事时挑几段最相关的带上，网页版也能用。
 * 以后做微调模块时，它就是训练数据。
 */
object Examples {
    data class Ex(val time: Long, val q: String, val a: String)
    const val MAX = 200
    const val MAX_Q = 1000
    const val MAX_A = 4000

    private fun file(c: Context, agent: String) =
        File(File(c.applicationContext.filesDir, "examples").apply { mkdirs() }, AgentAvatars.safe(agent) + ".json")

    fun all(c: Context, agent: String): List<Ex> = try {
        val f = file(c, agent)
        if (!f.isFile) emptyList() else decode(f.readText())
    } catch (e: Exception) { emptyList() }

    @Synchronized
    fun add(c: Context, agent: String, q: String, a: String): Boolean {
        val list = room(all(c, agent), Ex(System.currentTimeMillis(), q.take(MAX_Q), a.take(MAX_A))) ?: return false
        SafeWrite.text(file(c, agent), encode(list)); return true
    }
    const val FULL = "范例已达 $MAX 条上限，未保存。请先在智能体设置的「范例」中移除不需要的记录"
    /** 满了就不收，不悄悄挤掉最早的一条。同样的内容只留一条。 */
    fun room(now: List<Ex>, x: Ex): List<Ex>? = (now.filterNot { it.q == x.q && it.a == x.a } + x).takeIf { it.size <= MAX }

    @Synchronized
    fun remove(c: Context, agent: String, time: Long) {
        SafeWrite.text(file(c, agent), encode(all(c, agent).filterNot { it.time == time }))
    }

    fun has(c: Context, agent: String, q: String, a: String) = all(c, agent).any { it.q == q.take(MAX_Q) && it.a == a.take(MAX_A) }

    // ---- 纯逻辑（有测试） ----
    fun encode(list: List<Ex>): String {
        val a = JSONArray()
        for (e in list) a.put(JSONObject().put("t", e.time).put("q", e.q).put("a", e.a))
        return a.toString()
    }

    fun decode(s: String): List<Ex> {
        val a = JSONArray(s)
        return (0 until a.length()).map { val o = a.getJSONObject(it); Ex(o.getLong("t"), o.getString("q"), o.getString("a")) }
    }

    /** 挑和这次最相关的几段；一段都不相关就拿最新的，只为了让它记住风格。 */
    fun pick(task: String, list: List<Ex>, n: Int = 3): List<Ex> {
        if (list.isEmpty()) return emptyList()
        val hit = Knowledge.pick(task, list.map { it.time.toString() to (it.q + "\n" + it.a) }, n).map { p -> list.first { it.time.toString() == p.first } }
        return hit.ifEmpty { list.takeLast(minOf(2, n)) }
    }
}
