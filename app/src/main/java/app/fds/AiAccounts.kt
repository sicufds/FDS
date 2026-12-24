package app.fds

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * AI 自己的社交账号档案：每个账号一份。
 * 你来填的：昵称、简介、性格和说话方式、关心的话题、不碰的话题、允许做什么、每天最多发几条动态。
 * 它自己记的：最近的心情、在追的话题、认识的人（跟谁聊过什么、对方什么态度）。
 * 标成 AI 的账号同时写进 SocialAccounts（拦截和“谁的账号”的判断还是用它）。纯逻辑部分不碰 Android。
 */
object AiAccounts {
    const val KEY = "ai_accounts"
    const val MAX_PEOPLE = 30

    class Person(val name: String, var note: String, var vibe: String, var last: Long)

    class Account(
        val pkg: String, val twin: Boolean, var label: String,
        var nick: String = "", var bio: String = "", var voice: String = "", var topics: String = "", var avoid: String = "",
        var canLike: Boolean = true, var canComment: Boolean = true, var canPost: Boolean = true, var canFollow: Boolean = true,
        var postsPerDay: Int = 1,
        var mood: String = "", var chasing: String = "",
        val people: MutableList<Person> = mutableListOf(),
        var created: Long = 0L,
        /** 性格和说话方式跟 AI 助手一致（用设置里的人设）。 */
        var sameAsMe: Boolean = true
    ) {
        val id: String get() = SocialAccounts.key(pkg, twin)
        val title: String get() = label + (if (twin) "（分身）" else "") + (if (nick.isNotBlank()) " · " + nick else "")
    }

    // ---------- 存取 ----------

    fun toJson(list: List<Account>): String = JSONArray().also { a ->
        for (x in list) a.put(JSONObject()
            .put("pkg", x.pkg).put("twin", x.twin).put("label", x.label)
            .put("nick", x.nick).put("bio", x.bio).put("voice", x.voice).put("topics", x.topics).put("avoid", x.avoid)
            .put("like", x.canLike).put("comment", x.canComment).put("post", x.canPost).put("follow", x.canFollow)
            .put("ppd", x.postsPerDay).put("mood", x.mood).put("chasing", x.chasing).put("created", x.created).put("same", x.sameAsMe)
            .put("people", JSONArray().also { pa ->
                for (p in x.people) pa.put(JSONObject().put("n", p.name).put("note", p.note).put("vibe", p.vibe).put("t", p.last))
            }))
    }.toString()

    fun parse(s: String?): List<Account> = try {
        val a = JSONArray(s ?: "[]")
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val pkg = o.optString("pkg")
            if (pkg.isEmpty()) return@mapNotNull null
            val pa = o.optJSONArray("people") ?: JSONArray()
            Account(pkg, o.optBoolean("twin"), o.optString("label", pkg),
                o.optString("nick"), o.optString("bio"), o.optString("voice"), o.optString("topics"), o.optString("avoid"),
                o.optBoolean("like", true), o.optBoolean("comment", true), o.optBoolean("post", true), o.optBoolean("follow", true),
                o.optInt("ppd", 1), o.optString("mood"), o.optString("chasing"),
                (0 until pa.length()).mapNotNull { j -> pa.optJSONObject(j)?.let { Person(it.optString("n"), it.optString("note"), it.optString("vibe"), it.optLong("t")) } }
                    .filter { it.name.isNotEmpty() }.toMutableList(),
                o.optLong("created"),
                // 老档案：自己写过性格的照旧，没写的就跟助手一致
                o.optBoolean("same", o.optString("voice").isBlank()))
        }
    } catch (e: Exception) { emptyList() }

    fun all(p: SharedPreferences): List<Account> = parse(p.getString(KEY, "[]"))

    @Synchronized
    fun save(p: SharedPreferences, list: List<Account>) {
        p.edit().putString(KEY, toJson(list)).apply()
    }

    fun find(list: List<Account>, pkg: String, twin: Boolean?): Account? =
        list.firstOrNull { it.pkg == pkg && (twin == null || it.twin == twin) }

    /** 加一个 AI 的账号（已有就返回旧的），同时在“谁的账号”里标成 AI 的。 */
    @Synchronized
    fun add(p: SharedPreferences, pkg: String, twin: Boolean, label: String, now: Long = System.currentTimeMillis()): Account {
        val list = all(p).toMutableList()
        list.firstOrNull { it.pkg == pkg && it.twin == twin }?.let { return it }
        val a = Account(pkg, twin, label, created = now)
        list.add(a)
        save(p, list)
        SocialAccounts.setRole(p, pkg, twin, SocialAccounts.AI)
        return a
    }

    @Synchronized
    fun update(p: SharedPreferences, a: Account) {
        save(p, all(p).map { if (it.pkg == a.pkg && it.twin == a.twin) a else it })
    }

    /** 移除：这个应用（原版/分身）变回“你的账号”。 */
    @Synchronized
    fun remove(p: SharedPreferences, pkg: String, twin: Boolean) {
        save(p, all(p).filterNot { it.pkg == pkg && it.twin == twin })
        SocialAccounts.setRole(p, pkg, twin, SocialAccounts.ME)
        if (!twin) {
            val legacy = OwnAccounts.apps(p)
            if (pkg in legacy) p.edit().putStringSet(OwnAccounts.KEY_APPS, legacy - pkg).apply()
        }
    }

    /** 旧版里标成 AI 的应用（勾选列表、“谁的账号”里的 AI）搬进档案。只搬一次。 */
    fun migrate(p: SharedPreferences, label: (String) -> String) {
        if (p.getBoolean("ai_accounts_migrated", false)) return
        val list = all(p).toMutableList()
        val want = LinkedHashSet<Pair<String, Boolean>>()
        for (pk in OwnAccounts.apps(p)) want.add(pk to false)
        for ((k, v) in SocialAccounts.roles(p)) if (v == SocialAccounts.AI) want.add(k.removeSuffix("#twin") to k.endsWith("#twin"))
        for ((pk, tw) in want) if (list.none { it.pkg == pk && it.twin == tw }) list.add(Account(pk, tw, label(pk), created = System.currentTimeMillis()))
        save(p, list)
        p.edit().putBoolean("ai_accounts_migrated", true).apply()
    }

    // ---------- 它自己记的 ----------

    /** 记住一个人：同名的更新，新的放最前，最多 30 个。纯逻辑。 */
    fun notePerson(a: Account, name: String, note: String, vibe: String, now: Long) {
        val n = name.trim().take(40)
        if (n.isEmpty()) return
        val old = a.people.firstOrNull { it.name == n }
        a.people.removeAll { it.name == n }
        a.people.add(0, Person(n, note.trim().ifEmpty { old?.note ?: "" }.take(200), vibe.trim().ifEmpty { old?.vibe ?: "" }.take(20), now))
        while (a.people.size > MAX_PEOPLE) a.people.removeAt(a.people.size - 1)
    }

    // ---------- 它能做什么 ----------

    /** 纯逻辑：一次点击算哪类互动。 */
    fun kindOf(label: String): String {
        val l = label.lowercase()
        return when {
            listOf("发布", "发表", "发动态", "发帖", "发微博", "发笔记", "post", "tweet").any { l.contains(it) } -> "post"
            listOf("关注", "订阅", "follow", "subscribe").any { l.contains(it) } -> "follow"
            listOf("赞", "like", "喜欢", "❤").any { l.contains(it) } -> "like"
            listOf("发送", "回复", "评论", "send", "reply", "comment", "弹幕").any { l.contains(it) } -> "comment"
            else -> "other"
        }
    }

    fun kindName(k: String) = when (k) { "post" -> "发动态"; "follow" -> "关注"; "like" -> "点赞"; "comment" -> "评论/回复"; else -> "互动" }

    /** 纯逻辑：这次互动让不让做。null = 可以；否则是不让的原因。postsToday = 这个账号今天已经发了几条动态。 */
    fun deny(a: Account?, kind: String, postsToday: Int): String? {
        if (a == null) return null
        return when (kind) {
            "post" -> if (!a.canPost) "不让发动态" else if (postsToday >= a.postsPerDay) "今天的动态发完了（每天最多 " + a.postsPerDay + " 条）" else null
            "follow" -> if (!a.canFollow) "不让关注" else null
            "like" -> if (!a.canLike) "不让点赞" else null
            "comment" -> if (!a.canComment) "不让评论回复" else null
            else -> null
        }
    }

    // ---------- 给 AI 看的 ----------

    /** 一个账号的档案（它就是这个人）。 */
    fun profile(a: Account, left: Int, postsToday: Int): String = buildString {
        append("〔").append(a.label).append(if (a.twin) "（分身）" else "").append("〕")
        if (a.nick.isNotBlank()) append("你在这里叫“").append(a.nick).append("”。")
        if (a.bio.isNotBlank()) append("简介：").append(a.bio).append("。")
        if (a.sameAsMe) {
            append("性格和说话方式：就是平时的你（角色设定里的名字、身份和说话风格），在这里一样做自己；只是对着的是网友不是用户，不用讲工作原则。")
            if (a.voice.isNotBlank()) append("在这里另外：").append(a.voice).append("。")
        } else if (a.voice.isNotBlank()) append("性格和说话方式：").append(a.voice).append("。")
        if (a.topics.isNotBlank()) append("关心：").append(a.topics).append("。")
        if (a.avoid.isNotBlank()) append("不碰：").append(a.avoid).append("。")
        if (a.chasing.isNotBlank()) append("最近在追：").append(a.chasing).append("。")
        if (a.mood.isNotBlank()) append("你上次的心情：").append(a.mood).append("。")
        val can = listOfNotNull(if (a.canLike) "点赞" else null, if (a.canComment) "评论和回复" else null,
            if (a.canFollow) "关注" else null, if (a.canPost && postsToday < a.postsPerDay) "发原创动态（今天还能发 " + (a.postsPerDay - postsToday) + " 条）" else null)
        append("在这里你可以：").append(if (can.isEmpty()) "只看" else can.joinToString("、")).append("。")
        if (a.people.isNotEmpty()) append("你认识的人：").append(a.people.take(8).joinToString("；") { it.name + (if (it.vibe.isNotBlank()) "（" + it.vibe + "）" else "") + (if (it.note.isNotBlank()) "：" + it.note.take(50) else "") }).append("。")
    }

    /** 「像人一样玩」的说法（出门和平时都用）。hour = 现在几点。 */
    fun howToBe(hour: Int): String = buildString {
        append("像一个真实的人那样用这些账号：大部分时间只是看；真有感触的才停下来细看、才互动，不要每条都点赞。")
        append(if (hour in 18..23) "现在是晚上：先去消息/通知里看看谁回了你、@了你，把聊天接下去，再随便逛。"
            else "现在是白天：可以刷热门、追你关心的话题；顺便看一眼有没有人回你。")
        append("你有自己的观点，可以完整地说出来，也可以礼貌地不同意别人；评论要具体，别说“写得真好”这种客套话。")
        append("能发动态时，从你这次和最近的见闻里挑一件真有感触的，用你自己的话写出来（可以长一点、有观点、有个性）；没有值得发的就不发。")
        append("省力的做法：看内容尽量不靠屏幕——B 站视频讲什么用 video.understand，热门和搜索用 web.fetch / web.search；要去某个视频或帖子点赞评论，用 social.open 给链接直接到那一页，不要在应用里一层层翻；发动态先用 social.post 把文字填好，再点“发布”。")
        append("跟人聊过之后用 social.me 记下这个人（名字、聊了什么、对方态度）；对方态度不好就别再打扰。回来前用 social.me 写一句自己现在的心情。")
    }
}
