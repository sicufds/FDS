package app.fds

import android.content.Context
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** 一条“在某个应用里做某件事”的经验：走通过的路线，几句话。 */
data class Tip(val app: String, val pkg: String, val goal: String, val steps: String, val updated: Long)

/**
 * 经验本：AI 在别的应用里成功做完一件事后，把走通的路线存一句话；下次再做同样的事先查它，
 * 就不用读屏摸索（省 token）。应用改版走不通时，AI 摸索成功后覆盖旧的。所有角色共用。
 */
object Playbook {
    const val MAX = 60
    const val MAX_STEPS = 500

    private fun norm(s: String) = s.trim().lowercase()

    /** 纯逻辑：加入或覆盖（同一应用 + 同一目标），超过上限丢最旧的。 */
    fun upsert(list: List<Tip>, tip: Tip): List<Tip> {
        val rest = list.filterNot { norm(it.app) == norm(tip.app) && norm(it.goal) == norm(tip.goal) }
        return (rest + tip).sortedByDescending { it.updated }.take(MAX)
    }

    /** 纯逻辑：按应用名或包名查；给了目标就把更贴近的排前面。最多 [limit] 条。 */
    fun find(list: List<Tip>, query: String, goal: String = "", limit: Int = 3): List<Tip> {
        val q = norm(query)
        if (q.isEmpty()) return emptyList()
        val hits = list.filter {
            val a = norm(it.app)
            val p = norm(it.pkg)
            // 很短的应用名（X、QQ、微信）不拿来包含匹配，免得 Excel、QQ音乐、微信读书查到别人的卡
            (a.isNotEmpty() && (a == q || a.contains(q) || (a.length > 2 && q.contains(a)))) || (p.isNotEmpty() && (p.contains(q) || q.contains(p)))
        }
        val g = norm(goal)
        return if (g.isEmpty()) hits.sortedByDescending { it.updated }.take(limit)
        else hits.sortedWith(compareByDescending<Tip> { closeness(norm(it.goal), g) }.thenByDescending { it.updated }).take(limit)
    }

    /** 两个目标共有多少个相邻的两字组合，粗略判断是不是同一类事。 */
    fun closeness(a: String, b: String): Int {
        if (a == b) return 1000
        if (a.contains(b) || b.contains(a)) return 500
        val pairs = a.windowed(2).toSet()
        return b.windowed(2).count { it in pairs }
    }

    /**
     * FDS 自带的“玩法卡”：常用社交软件的基本路线（updated=0，排在用户自己存的后面）。
     * 只写大致位置，应用改版时 AI 摸索成功后 save 一条新的就会排在前面。
     */
    val BUILTIN: List<Tip> = listOf(
        Tip("微信", "com.tencent.mm", "看消息", "底部「微信」标签是聊天列表，有未读的头像旁有红点数字；点进某个聊天，最新消息在最下面，screen.read 读；更早的 screen.scroll up；回列表按 screen.back。", 0L),
        Tip("微信", "com.tencent.mm", "写回复", "进到聊天后点底部输入框，用 screen.type_text 写好回复；右边出现的「发送」由用户自己按（你自己的账号除外）。朋友圈在底部「发现」里。红包、转账消息不要点。", 0L),
        Tip("QQ", "com.tencent.mobileqq", "看消息", "底部「消息」标签是聊天列表；点进聊天，最新消息在最下面；写回复点底部输入框再 screen.type_text，「发送」由用户自己按（你自己的账号除外）。红包不要点。", 0L),
        Tip("X", "com.twitter.android", "看通知和私信", "底部一排图标里有 首页、搜索、通知（铃铛）、私信（信封）；通知页能看到他人回复和 @；帖子很长就点进去看全文和下方的回复。", 0L),
        Tip("X", "com.twitter.android", "回复和发帖", "回复：点帖子下方的对话气泡图标，在输入框 screen.type_text；发新帖：首页右下角的「+」。右上角的「回复/发帖/Post」按钮由用户自己按（你自己的账号除外）。英文界面就看 Reply / Post。", 0L),
        Tip("Facebook", "com.facebook.katana", "看动态和评论", "一排标签里有 首页、好友、通知（铃铛）、菜单；评论：点帖子下方「评论/Comment」再 screen.type_text，发送由用户自己按（你自己的账号除外）。私信在另一个应用 Messenger（com.facebook.orca）。", 0L)
    )

    fun remove(list: List<Tip>, app: String, goal: String): List<Tip> =
        list.filterNot { norm(it.app) == norm(app) && (goal.isBlank() || norm(it.goal) == norm(goal)) }

    fun toJson(list: List<Tip>): String = JsonArray(list.map {
        buildJsonObject { put("a", it.app); put("p", it.pkg); put("g", it.goal); put("s", it.steps); put("t", it.updated) }
    }).toString()

    fun parse(text: String): List<Tip> =
        (Json.parseToJsonElement(text) as? JsonArray)?.mapNotNull {
            val o = it as? JsonObject ?: return@mapNotNull null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
            if (s("a").isEmpty() || s("g").isEmpty() || s("s").isEmpty()) null
            else Tip(s("a"), s("p"), s("g"), s("s"), (o["t"] as? JsonPrimitive)?.longOrNull ?: 0L)
        } ?: emptyList()

    private fun file(c: Context) = File(c.applicationContext.filesDir, "playbook.json")

    fun load(c: Context): List<Tip> = try {
        parse(file(c).takeIf { it.exists() }?.readText() ?: "[]")
    } catch (e: Exception) { emptyList() }

    @Synchronized
    fun save(c: Context, tip: Tip) {
        SafeWrite.text(file(c), toJson(upsert(load(c), tip)))
    }

    @Synchronized
    fun delete(c: Context, app: String, goal: String): Int {
        val before = load(c)
        val after = remove(before, app, goal)
        SafeWrite.text(file(c), toJson(after))
        return before.size - after.size
    }
}
