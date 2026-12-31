package app.fds

import java.util.Calendar

internal enum class DutyKind(val label: String) { MESSAGES("聊天消息"), COMMENTS("视频评论"), DM("平台私信") }
internal enum class DutyReply(val label: String) { SUMMARY("仅汇总"), DRAFT("拟回复"), REPLY("允许回复") }

internal data class Duty(
    val id: String, val role: String, val account: String, val created: Long,
    val hour: Int, val minute: Int, val kinds: Set<DutyKind>, val reply: DutyReply,
    val note: String, val enabled: Boolean, val next: Long = 0, val last: Long = 0,
    val status: String = "", val revision: String = "", val nick: String = "", val day: String = ""
)

/** Local wall-clock schedule. Each configured slot is independent, even on the same account. */
internal object DutyRules {
    const val WINDOW = 3 * 60 * 60 * 1000L
    const val RETRY = 10 * 60 * 1000L
    fun day(at: Long): String = Calendar.getInstance().run {
        timeInMillis = at
        "${get(Calendar.YEAR)}-${get(Calendar.DAY_OF_YEAR)}"
    }
    fun next(t: Duty, now: Long): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = now
        if (day(now) == t.day) c.add(Calendar.DATE, 1)
        fun slot() {
            c.set(Calendar.HOUR_OF_DAY, t.hour)
            c.set(Calendar.MINUTE, t.minute)
            c.set(Calendar.SECOND, 0)
            c.set(Calendar.MILLISECOND, 0)
        }
        slot()
        if (c.timeInMillis <= now) { c.add(Calendar.DATE, 1); slot() }
        return c.timeInMillis
    }
    fun expired(t: Duty, now: Long) = now - t.next > WINDOW || day(t.next) != day(now) || t.day == day(now)
    fun conflict(all: List<Duty>, t: Duty): String? {
        if (t.hour !in 0..23 || t.minute !in 0..59 || t.kinds.isEmpty() || t.note.length > 140) return "请选择时间和任务，补充说明限 140 字"
        val rest = all.filter { it.id != t.id }
        if (rest.size >= 32) return "任务已达 32 条上限"
        val same = rest.filter { it.account.removePrefix("self:") == t.account.removePrefix("self:") && it.created == t.created }
        if (t.account.startsWith("self:") && t.reply == DutyReply.REPLY) return "个人账号仅可汇总或拟回复"
        if (same.any { it.role != t.role }) return "这个账号已分给其他智能体，请先移除原任务"
        if (same.any { it.hour == t.hour && it.minute == t.minute && it.kinds.any(t.kinds::contains) })
            return "相同时段已有这项任务，请编辑原任务"
        return null
    }
    fun match(t: Duty, id: String, created: Long, nick: String) =
        t.account == id && t.created > 0 && t.created == created && t.nick == nick
    fun same(t: Duty, saved: Duty?) =
        saved != null && t.id == saved.id && t.revision.isNotBlank() && t.revision == saved.revision && saved.enabled
    private val navigation = setOf("消息", "消息中心", "我的消息", "个人主页", "我的主页", "个人中心", "收件箱", "消息列表", "互动", "评论与回复", "评论与@我", "私信", "私信列表", "私信消息", "我的", "我",
        "评论", "全部评论", "评论和@", "评论和提及", "收到的评论", "评论管理", "互动消息", "互动通知",
        "回复我的", "未读消息", "查看更多", "展开回复", "返回", "通知", "创作中心", "创作者中心",
        "Messages", "Inbox", "Comments", "Notifications", "Me", "Profile", "Back")
    private val unread = Regex("""[^/\\:：<>@]{1,36}[ ·，,。]+(?:[0-9]{1,3}条未读消息|未读消息[0-9]{1,3}条|[0-9]{1,3} unread messages?)""")
    fun inboxRow(text: String) = text.none { it.isISOControl() } && unread.matches(text) &&
        listOf("发红包","删除","清空","关注","转账","发送","支付","购买","链接","分享","同意").none { it in text }
    val profileLinks = setOf("我的","我","个人中心","个人主页","我的主页","返回","Profile","Me","Back")
    private val threads = setOf("私信","私信列表","私信消息","未读消息")
    private val comments = setOf("评论","全部评论","评论和@","评论和提及","收到的评论","评论管理","评论与回复",
        "评论与@我","回复我的","展开回复","回复评论","创作中心","创作者中心","Comments")
    fun canTap(t: Duty, label: String, verified: Boolean, hasInput: Boolean, staged: Boolean): Boolean {
        if (label in profileLinks) return true
        if (!verified) return false
        val reply = t.reply == DutyReply.REPLY && !t.account.startsWith("self:")
        if (label == "发送" || label == "Send") return reply && staged && hasInput
        if (hasInput || staged) return false
        val chat = DutyKind.MESSAGES in t.kinds || DutyKind.DM in t.kinds
        if (label in comments && DutyKind.COMMENTS !in t.kinds) return false
        if (label in threads && !chat) return false
        return tapAllowed(label,reply) || (chat && inboxRow(label))
    }
    fun tapAllowed(text: String, reply: Boolean): Boolean {
        val v = text.trim()
        if (v in navigation) return true
        if (!reply || v.isBlank() || v.length > 48 || v.any { it.isISOControl() }) return false
        // Never allow arbitrary element numbers, links, destructive actions or unrelated interactions.
        return v in setOf("回复", "发送", "回复评论", "Reply", "Send")
    }
}
