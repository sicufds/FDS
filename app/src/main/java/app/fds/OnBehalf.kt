package app.fds

import android.content.Context
import app.fds.relay.ExternalPairing
import org.json.JSONArray
import org.json.JSONObject

/**
 * 谁正在请别的 AI 帮忙。
 *
 * 低权限的智能体可以把指令发给网页版 ChatGPT，而同一个 ChatGPT 账号又连着手机、级别更高：它照做，就等于替前者越权
 * （创始人 2026-12-23 实测：露米被禁止打开 Claude，请 ChatGPT 打开就成功了）。所以外部 AI 操作手机时，
 * 只要有人正在请它帮忙，就按两者中更严的权限判断，见 [CageRuntime.decide]。
 *
 * 分不清某一步是用户自己让它做的，还是替别人做的，一律按替别人做处理。
 * 记录写在本机：FDS 中途被关掉，对方的服务器仍可能把那句话做完。
 */
internal object OnBehalf {
    private const val KEY = "on_behalf_v1"
    /** 回答已经取回来：它做完了，留一点余地。 */
    private const val AFTER_MS = 2 * 60_000L
    /** 没等到回答，或是在它的应用里打的字：不知道它什么时候做完。 */
    private const val LATE_MS = 10 * 60_000L

    /** 手机里正在跑的任务是哪个角色的。网页版 AI 当大脑时，问它的就是这个角色。 */
    @Volatile var task: String? = null

    private val FAMILY = listOf(
        "openai" to listOf("chatgpt", "openai", "gpt", "codex"), "anthropic" to listOf("claude", "anthropic"),
        "gemini" to listOf("gemini", "apps.bard"), "deepseek" to listOf("deepseek"), "kimi" to listOf("kimi", "moonshot"),
        "doubao" to listOf("doubao", "豆包", "larus.nova"), "qwen" to listOf("qwen", "tongyi", "通义", "千问"), "yuanbao" to listOf("yuanbao", "元宝"), "grok" to listOf("grok"))

    /** 网站、应用包名或连接名属于哪家 AI；认不出返回空。 */
    fun family(s: String): String? = s.lowercase().let { t -> FAMILY.firstOrNull { (_, w) -> w.any { it in t } }?.first }

    /** 问的是 site，来操作的是名叫 name 的连接：会不会是同一个 AI。有一边认不出就当作是。 */
    fun mayBe(site: String, name: String): Boolean { val a = family(site); val b = family(name); return a == null || b == null || a == b }

    data class Entry(val id: Long, val site: String, val subject: String, val until: Long)

    /** 还在有效期内、可能是这个连接、又不是它自己的，都算。 */
    fun pick(all: List<Entry>, now: Long, self: String, name: String): Set<String> =
        all.filter { it.until > now && it.subject != self && mayBe(it.site, name) }.map { it.subject }.toSet()

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
    private fun load(c: Context): List<Entry> = prefs(c).getString(KEY, null)?.let { raw ->
        val a = JSONArray(raw); (0 until a.length()).map { a.getJSONObject(it) }.map { Entry(it.getLong("id"), it.getString("site"), it.getString("who"), it.getLong("until")) } } ?: emptyList()
    private fun save(c: Context, l: List<Entry>) { prefs(c).edit().putString(KEY, JSONArray(l.map { JSONObject().put("id", it.id).put("site", it.site).put("who", it.subject).put("until", it.until) }).toString()).commit() }

    /** 记到 until 为止；同一个 id 再记一次就是改时间。 */
    @Synchronized private fun note(c: Context, e: Entry) {
        val now = System.currentTimeMillis()
        val rest = try { load(c) } catch (_: Exception) { emptyList() }.filter { it.until > now && it.id != e.id }
        save(c, rest.takeLast(60) + e)
    }

    /** 问网页版 AI 的全过程都包在里面。用户自己发起的（没有智能体在调用）不记。 */
    fun <T> asking(c: Context, site: String, maxWaitMs: Long, answered: (T) -> Boolean, block: () -> T): T {
        val who = CageRuntime.caller()?.subject ?: task ?: return block()
        val id = System.nanoTime(); var ok = false
        note(c, Entry(id, site, who, System.currentTimeMillis() + 2 * maxWaitMs + LATE_MS))
        try { return block().also { ok = answered(it) } }
        finally { note(c, Entry(id, site, who, System.currentTimeMillis() + if (ok) AFTER_MS else LATE_MS)) }
    }

    /** 智能体在别的 AI 的应用里点击或输入，也是在请它帮忙。sure：已知对方就是 AI，认不出是哪家也记。 */
    fun touching(c: Context, subject: String, apps: Set<String>, sure: Boolean = false) {
        for (p in apps) if (sure || family(p) != null) note(c, Entry(("$subject $p").hashCode().toLong(), p, subject, System.currentTimeMillis() + LATE_MS))
    }

    /** 这个连接现在可能在替谁办事。记录坏了就清掉并报错：调用方拒绝这一步，下一步恢复正常。 */
    @Synchronized fun askers(c: Context, self: String): Set<String> {
        val all = try { load(c) } catch (e: Exception) { prefs(c).edit().remove(KEY).commit(); throw e }; if (all.isEmpty()) return emptySet()
        return pick(all, System.currentTimeMillis(), self, name(c, self) ?: "")
    }

    fun name(c: Context, subject: String): String? = try {
        if (subject.startsWith("device:")) app.fds.relay.link.Devices.controllers(c).firstOrNull { Principals.deviceId(it.id) == subject }?.name
        else if (subject.startsWith("ext:")) ExternalPairing.current.connections().firstOrNull { "ext:" + it.id == subject }?.name
        else Characters.nameOf(c, subject.removePrefix("local:"))
    } catch (_: Exception) { null }
}
