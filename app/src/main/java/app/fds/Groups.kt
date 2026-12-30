package app.fds

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * 1.9.199：群聊。一个群 = 名字 + 几个智能体（角色）。
 * 发言规则：@ 了谁谁回答（按 @ 的顺序一个接一个）；没 @ 任何人就由群里第一个（主持）回答。
 * 每个智能体用自己的人设、AI、工作区和工具；群里的聊天记录单独存。
 */
object Groups {
    data class Group(val id: String, val name: String, val members: List<String>)
    data class Msg(val time: Long, val from: String, val text: String)   // from = "user" 或角色 id

    private const val KEY = "groups"
    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)

    fun all(c: Context): List<Group> = try {
        val a = JSONArray(prefs(c).getString(KEY, "[]") ?: "[]")
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val m = o.getJSONArray("members")
            Group(o.getString("id"), o.getString("name"), (0 until m.length()).map { m.getString(it) })
        }
    } catch (e: Exception) { emptyList() }

    private fun save(c: Context, list: List<Group>) {
        val a = JSONArray()
        for (g in list) a.put(JSONObject().put("id", g.id).put("name", g.name).put("members", JSONArray(g.members)))
        prefs(c).edit().putString(KEY, a.toString()).apply()
    }

    fun create(c: Context, name: String, members: List<String>): Group {
        val g = Group("g" + java.lang.Long.toString(System.currentTimeMillis(), 36), name.trim().take(30).ifBlank { "群聊" }, members.distinct())
        save(c, all(c) + g)
        return g
    }

    fun update(c: Context, g: Group) = save(c, all(c).map { if (it.id == g.id) g else it })

    fun delete(c: Context, id: String) {
        save(c, all(c).filter { it.id != id })
        file(c, id).delete()
    }

    fun byId(c: Context, id: String) = all(c).firstOrNull { it.id == id }

    private fun file(c: Context, id: String) = File(c.applicationContext.filesDir, "group_" + id.filter { it.isLetterOrDigit() } + ".json")

    fun messages(c: Context, id: String): List<Msg> = try {
        val f = file(c, id)
        if (!f.isFile) emptyList() else {
            val a = JSONArray(f.readText())
            (0 until a.length()).map { val o = a.getJSONObject(it); Msg(o.getLong("t"), o.getString("f"), o.getString("x")) }
        }
    } catch (e: Exception) { emptyList() }

    @Synchronized
    fun add(c: Context, id: String, m: Msg) {
        val list = (messages(c, id) + m).takeLast(400)
        val a = JSONArray()
        for (x in list) a.put(JSONObject().put("t", x.time).put("f", x.from).put("x", x.text))
        SafeWrite.text(file(c, id), a.toString())
    }

    /** 删掉的智能体从所有群里去掉。原来由它主持的，下一个成员接任。 */
    fun drop(c: Context, member: String) { val l = all(c); if (l.any { member in it.members }) save(c, l.map { it.copy(members = it.members - member) }) }

    /** 删除智能体前告诉用户会影响哪些群。没有影响就是空。 */
    fun dropNote(groups: List<Group>, member: String, name: (String) -> String): String =
        groups.filter { member in it.members }.joinToString("") { g ->
            val rest = g.members - member
            "\n群聊「${g.name}」：" + (if (rest.isEmpty()) "将没有成员" else if (g.members.first() == member) "改由「${name(rest.first())}」主持" else "移出该成员") + "。" }

    /**
     * 文字里 @ 了谁，按出现的顺序。名字有包含关系时认最长的：@小宁老师 不会把「小宁」也叫来。
     */
    internal fun mentioned(text: String, members: List<String>, names: Map<String, String>): List<String> {
        val byName = members.mapNotNull { id -> names[id]?.takeIf { it.isNotEmpty() }?.let { it to id } }.sortedByDescending { it.first.length }
        val out = LinkedHashSet<String>(); var i = text.indexOf('@')
        while (i >= 0) { val hit = byName.firstOrNull { text.startsWith(it.first, i + 1) }
            if (hit != null) byName.filter { it.first == hit.first }.forEach { out.add(it.second) }
            i = text.indexOf('@', i + 1) }
        return out.toList()
    }

    /** 谁该回答：按 @ 的顺序；没 @ 就是第一个成员。names = 角色 id → 名字。 */
    fun responders(text: String, members: List<String>, names: Map<String, String>): List<String> {
        val hits = mentioned(text, members, names)
        if (text.contains("@所有人") || text.contains("@全体")) return members
        return hits.ifEmpty { members.take(1) }
    }

    /** 1.9.204：智能体回答里 @ 了别的成员，就轮到被 @ 的人接着说（不 @ 自己、不重复排队；@所有人 不算，免得刷屏）。 */
    fun relayed(answer: String, members: List<String>, names: Map<String, String>, me: String, queued: Collection<String>): List<String> =
        mentioned(answer, members, names).filter { it != me && it !in queued }

    /** 用户发一条消息，最多轮这么多次发言（互相 @ 不会无限接力）。 */
    const val MAX_TURNS = 8
    /** 较早的消息每条带多少字。 */
    private const val OLD = 800

    /** 发给某个成员的任务：最近的群聊记录 + 轮到你了。 */
    fun prompt(groupName: String, history: List<Msg>, names: Map<String, String>, me: String): String {
        // 用户刚说的那条和上一个成员的回答要一字不少：以前每条都只取前 800 字，写在末尾的要求就没了。更早的才截短
        val recent = history.takeLast(20); val asked = recent.indexOfLast { it.from == "user" }
        val lines = recent.withIndex().joinToString("\n") { (i, m) ->
            (if (m.from == "user") "用户" else (names[m.from] ?: "智能体")) + "：" +
                (if (i == asked || i == recent.lastIndex || m.text.length <= OLD) m.text else m.text.take(OLD) + "（较早的消息，后面 ${m.text.length - OLD} 字已省略）")
        }
        return "【群聊「$groupName」】群里有：用户、" + names.values.joinToString("、") + "。\n最近的聊天：\n" + lines +
            "\n\n现在轮到你（" + (names[me] ?: "") + "）回应。只代表你自己说话；需要动手就用工具做；他人已做完的事不要重复。需要某个成员接着做，就在回答里写 @他的名字。"
    }
}
