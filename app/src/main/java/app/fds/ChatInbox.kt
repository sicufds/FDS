package app.fds

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.SharedPreferences
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * 聊天软件（QQ / TIM）里 AI 自己账号收到的消息：从通知栏拿，不用打开 QQ 读屏。
 * 只记 AI 自己的账号（原版/分身分开判断），用户自己的 QQ 消息一条都不记。
 * 通知的“点击动作”留在内存里：回复时用它直接打开那个聊天窗口。纯逻辑部分不碰 Android。
 */
object ChatInbox {
    val CHAT_APPS = setOf("com.tencent.mobileqq", "com.tencent.tim", "com.tencent.qqlite")
    const val KEY = "chat_inbox"
    const val MAX = 150
    const val ME = "我"

    class Msg(val pkg: String, val twin: Boolean, val chat: String, val sender: String, val text: String, val t: Long, var seen: Boolean = false) {
        val chatKey: String get() = SocialAccounts.key(pkg, twin) + "|" + chat
    }

    // ---------- 纯逻辑 ----------

    /** 通知的标题和正文 → (聊天名, 发消息的人, 内容)。汇总类通知（“有 3 个联系人发来消息”）返回 null。 */
    fun parse(title: String, text: String): Triple<String, String, String>? {
        var chat = title.trim()
        var body = text.trim()
        if (chat.isEmpty() || body.isEmpty()) return null
        if (chat == "QQ" || chat == "TIM" || Regex("\\d+\\s*个联系人").containsMatchIn(body) || Regex("^有\\s*\\d+\\s*条新消息").containsMatchIn(body)) return null
        chat = chat.replace(Regex("\\s*[(（\\[【]\\s*\\d+\\s*条(新消息)?\\s*[)）\\]】]\\s*$"), "").trim()
        body = body.replace(Regex("^\\s*[\\[【]\\s*\\d+\\s*条\\s*[\\]】]\\s*"), "").trim()
        var sender = chat
        val m = Regex("^([^:：\\n]{1,24})[:：]\\s*(.+)$", RegexOption.DOT_MATCHES_ALL).find(body)
        if (m != null && !m.groupValues[1].contains("http")) { sender = m.groupValues[1].trim(); body = m.groupValues[2].trim() }
        if (chat.isEmpty() || body.isEmpty()) return null
        return Triple(chat, sender, body)
    }

    /** 纯逻辑：验证码、长数字不给 AI 看。 */
    fun mask(s: String): String =
        if (Regex("验证码|校验码|动态码|密码").containsMatchIn(s)) "[可能含验证码或密码，已隐藏]"
        else s.replace(Regex("\\d{6,}"), "****").take(500)

    /** 纯逻辑：加一条（同一个聊天最近刚收过一模一样的就不重复加）。返回新列表和是不是真的加了。 */
    fun merge(list: List<Msg>, m: Msg): Pair<List<Msg>, Boolean> {
        val dup = list.takeLast(30).any { it.chatKey == m.chatKey && it.sender == m.sender && it.text == m.text && m.t - it.t < 10 * 60_000L }
        if (dup) return list to false
        return (list + m).takeLast(MAX) to true
    }

    /** 纯逻辑：按聊天名找（完全一样 > 开头一样 > 包含），取最近的一条别人发来的。 */
    fun find(list: List<Msg>, q: String): Msg? {
        val k = q.trim()
        if (k.isEmpty()) return list.lastOrNull { it.sender != ME }
        val others = list.filter { it.sender != ME }
        return others.lastOrNull { it.chat == k } ?: others.lastOrNull { it.chat.startsWith(k) || k.startsWith(it.chat) }
            ?: others.lastOrNull { it.chat.contains(k) || it.sender == k }
    }

    /** 纯逻辑：给 AI 看的一行。 */
    fun line(m: Msg, now: Long): String {
        val mins = ((now - m.t) / 60_000L).coerceAtLeast(0)
        val ago = when { mins < 1 -> "刚刚"; mins < 60 -> "$mins 分钟前"; mins < 1440 -> "" + (mins / 60) + " 小时前"; else -> "" + (mins / 1440) + " 天前" }
        val who = if (m.sender == m.chat) m.sender else m.sender + "（在「" + m.chat + "」里）"
        return "[" + ago + "] " + (if (m.sender == ME) "我" else who) + "：" + m.text
    }

    // ---------- 存取 ----------

    fun all(p: SharedPreferences): List<Msg> = try {
        val a = JSONArray(p.getString(KEY, "[]") ?: "[]")
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            Msg(o.optString("p"), o.optBoolean("w"), o.optString("c"), o.optString("s"), o.optString("x"), o.optLong("t"), o.optBoolean("r"))
        }.filter { it.pkg.isNotEmpty() && it.chat.isNotEmpty() }
    } catch (e: Exception) { emptyList() }

    @Synchronized
    fun save(p: SharedPreferences, list: List<Msg>) {
        val a = JSONArray()
        for (m in list.takeLast(MAX)) a.put(JSONObject().put("p", m.pkg).put("w", m.twin).put("c", m.chat).put("s", m.sender).put("x", m.text).put("t", m.t).put("r", m.seen))
        p.edit().putString(KEY, a.toString()).apply()
    }

    fun unread(p: SharedPreferences): List<Msg> = all(p).filter { !it.seen && it.sender != ME }

    @Synchronized
    fun markSeen(p: SharedPreferences, chatKey: String? = null) {
        val list = all(p)
        for (m in list) if (chatKey == null || m.chatKey == chatKey) m.seen = true
        save(p, list)
    }

    @Synchronized
    fun noteSent(p: SharedPreferences, to: Msg, text: String) {
        save(p, merge(all(p), Msg(to.pkg, to.twin, to.chat, ME, text.take(500), System.currentTimeMillis(), true)).first)
    }

    /** 出门时给 AI 的一句话（没有未读就是空）。 */
    fun unreadLine(p: SharedPreferences): String {
        val u = unread(p)
        if (u.isEmpty()) return ""
        val chats = u.map { it.chat }.distinct()
        return "QQ 上有 " + u.size + " 条未读（" + chats.take(4).joinToString("、") + "），用 social.inbox 看、social.reply 回，不用打开 QQ 翻找"
    }

    // ---------- 通知 ----------

    private val intents = ConcurrentHashMap<String, PendingIntent>()

    fun intentFor(chatKey: String): PendingIntent? = intents[chatKey]

    /** 这个应用（原版/分身）登录的是不是 AI 自己的账号。 */
    fun aiAccount(p: SharedPreferences, pkg: String, twin: Boolean): Boolean =
        SocialAccounts.decide(SocialAccounts.roles(p), OwnAccounts.whole(p) || pkg in OwnAccounts.apps(p), pkg,
            if (twin) SocialAccounts.TWIN else SocialAccounts.MAIN) == SocialAccounts.AI

    /** 有没有登记过 AI 的聊天账号（没有就不把这两个工具给 AI）。 */
    fun hasAccount(p: SharedPreferences): Boolean =
        CHAT_APPS.any { aiAccount(p, it, false) || aiAccount(p, it, true) }

    fun isTwin(sbn: StatusBarNotification): Boolean = try {
        sbn.user.hashCode() != android.os.Process.myUserHandle().hashCode()
    } catch (e: Throwable) { false }

    /** 通知来了：是 AI 自己的 QQ 就记下来。返回新记下的消息（没有就是空）。 */
    @Suppress("DEPRECATION")
    fun onPosted(c: Context, sbn: StatusBarNotification): List<Msg> {
        val pkg = sbn.packageName ?: return emptyList()
        if (pkg !in CHAT_APPS) return emptyList()
        val n = sbn.notification ?: return emptyList()
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return emptyList()
        val p = c.getSharedPreferences("fds_prefs", Context.MODE_PRIVATE)
        val twin = isTwin(sbn)
        if (!aiAccount(p, pkg, twin)) return emptyList()
        val ex = n.extras ?: return emptyList()
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val found = mutableListOf<Triple<String, String, String>>()
        val arr = try { ex.getParcelableArray(Notification.EXTRA_MESSAGES) } catch (e: Throwable) { null }
        if (arr != null && arr.isNotEmpty()) {
            val conv = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.takeIf { it.isNotBlank() } ?: title
            for (b in arr.takeLast(5)) {
                val bd = b as? android.os.Bundle ?: continue
                val t = bd.getCharSequence("text")?.toString().orEmpty()
                val s = bd.getCharSequence("sender")?.toString().orEmpty()
                val r = parse(conv, if (s.isNotBlank()) "$s：$t" else t) ?: continue
                found.add(r)
            }
        }
        if (found.isEmpty()) {
            val text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
            parse(title, text)?.let { found.add(it) }
        }
        if (found.isEmpty()) return emptyList()
        val added = mutableListOf<Msg>()
        synchronized(this) {
            var list = all(p)
            val now = System.currentTimeMillis()
            for ((chat, sender, body) in found) {
                val m = Msg(pkg, twin, chat, sender, mask(body), now)
                n.contentIntent?.let { intents[m.chatKey] = it }
                val (nl, ok) = merge(list, m)
                list = nl
                if (ok) added.add(m)
            }
            if (added.isNotEmpty()) save(p, list)
        }
        return added
    }
}
