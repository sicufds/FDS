package app.fds.qqarchive

import org.json.JSONArray
import org.json.JSONObject

/** Pure conversion for one explicitly selected account and conversation. No I/O. */
internal object PersonalWire {
    data class Batch(val rows: List<PersonalChannel.Event>, val older: String?, val skipped: Int)

    private const val PAGE_SIZE = 20
    private const val BODY_LIMIT = 65536
    private const val SEGMENT_LIMIT = 256

    // Reject floating point, signs on account IDs, noncanonical strings and lossy JSON conversions.
    private fun decimal(value: Any?, signed: Boolean = false): String? {
        val raw = when (value) {
            is String, is Long, is Int -> value.toString()
            else -> return null
        }
        if (raw.length !in 1..20) return null
        val n = raw.toLongOrNull() ?: return null
        if (raw != n.toString() || n == 0L || (!signed && n < 0L)) return null
        return raw
    }

    private fun checkAccount(o: JSONObject, account: String) {
        require(decimal(account) == account)
        if (o.has("self_id")) require(decimal(o.opt("self_id")) == account) { "账号不匹配" }
    }

    private fun String.validLabel(): Boolean = length in 1..160 && isNotBlank() &&
        none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }

    // Only keep the media type. Neither URLs, base64, remote paths nor nested payloads are followed.
    private fun placeholder(type: String) = when (type) {
        "image" -> "[图片]"
        "video" -> "[视频]"
        "file" -> "[文件]"
        "record" -> "[语音]"
        "face" -> "[表情]"
        "reply" -> "[引用]"
        "at" -> "[提及]"
        "forward" -> "[转发]"
        else -> ""
    }

    private fun message(o: JSONObject): String? {
        val input = if (o.has("message")) o.opt("message") else o.opt("raw_message")
        val body = StringBuilder()
        when (input) {
            is String -> {
                if (input.length > BODY_LIMIT) return null
                var start = 0
                var count = 0
                while (start < input.length) {
                    val open = input.indexOf("[CQ:", start)
                    if (open < 0) { body.append(input, start, input.length); break }
                    if (++count > SEGMENT_LIMIT) return null
                    body.append(input, start, open)
                    val close = input.indexOf(']', open + 4)
                    if (close < 0) return null
                    body.append(placeholder(input.substring(open + 4, close).substringBefore(',')))
                    start = close + 1
                }
            }
            is JSONArray -> {
                if (input.length() !in 1..SEGMENT_LIMIT) return null
                for (i in 0 until input.length()) {
                    val segment = input.optJSONObject(i) ?: return null
                    val type = segment.opt("type") as? String ?: return null
                    val s = if (type == "text") {
                        segment.optJSONObject("data")?.opt("text") as? String ?: return null
                    } else placeholder(type)
                    if (s.length > BODY_LIMIT - body.length) return null
                    body.append(s)
                }
            }
            else -> return null
        }
        return body.toString().takeIf { it.length <= BODY_LIMIT && it.isNotBlank() && '\u0000' !in it }
    }

    fun event(o: JSONObject, account: String, room: PersonalChannel.Chat, history: Boolean): PersonalChannel.Event? {
        checkAccount(o, account)
        if (!history && !o.has("self_id")) return null
        val post = o.opt("post_type")
        if (!(history && post == null) && post != "message" && post != "message_sent") return null
        if (decimal(room.id) != room.id) return null
        val sender = o.optJSONObject("sender") ?: return null
        val author = decimal(sender.opt("user_id")) ?: return null
        if (post == "message_sent" && author != account) return null
        val group = room.kind == PersonalChannel.Kind.GROUP
        if (group) {
            if (o.opt("message_type") != "group" || decimal(o.opt("group_id")) != room.id) return null
            if (o.has("user_id") && decimal(o.opt("user_id")) != author) return null
        } else {
            if (o.opt("message_type") != "private" || room.id == account) return null
            if (o.has("group_id") && o.opt("group_id").toString() != "0") return null
            if (author != account && author != room.id) return null
            if (o.has("peer_id") && decimal(o.opt("peer_id")) != room.id) return null
            if (o.has("user_id") && decimal(o.opt("user_id")) !in setOf(author, room.id)) return null
            if (o.has("target_id") && decimal(o.opt("target_id")) !=
                (if (author == account) room.id else account)) return null
            // A self-authored private event without an explicit peer cannot be assigned safely.
            if (author == account && !o.has("peer_id") && !o.has("target_id")) return null
        }
        val id = decimal(o.opt("message_id"), signed = true) ?: return null
        val seconds = decimal(o.opt("time"))?.toLong() ?: return null
        if (seconds > 253402300799L) return null
        val card = if (group) sender.opt("card") as? String else null
        val name = card?.takeIf { it.validLabel() }
            ?: (sender.opt("nickname") as? String)?.takeIf { it.validLabel() }
            ?: if (author == account) "我" else if (group) "群成员" else "对方"
        return PersonalChannel.Event(account, room, id, author, name, message(o) ?: return null, seconds * 1000L)
    }

    fun page(data: JSONObject, account: String, room: PersonalChannel.Chat, anchor: String?): Batch {
        checkAccount(data, account)
        require(anchor == null || decimal(anchor, true) == anchor)
        val a = requireNotNull(data.optJSONArray("messages"))
        require(a.length() <= PAGE_SIZE)
        val seen = linkedMapOf<String, PersonalChannel.Event>()
        var chars = 0
        for (i in 0 until a.length()) {
            val row = event(a.optJSONObject(i) ?: continue, account, room, history = true) ?: continue
            val old = seen[row.id]
            if (old != null) {
                require(old.author == row.author && old.sentAt == row.sentAt && old.body == row.body) {
                    "历史记录编号冲突"
                }
                continue
            }
            chars += row.body.length
            require(chars <= PersonalChannel.MAX_CHARS)
            seen[row.id] = row
        }
        val boundary = anchor?.let { seen[it]?.sentAt } ?: Long.MAX_VALUE
        val rows = seen.values.filter { it.id != anchor && it.sentAt <= boundary }.sortedBy { it.sentAt }
        val older = rows.firstOrNull()?.id
        return Batch(rows, older, a.length() - rows.size)
    }

    private fun destination(room: PersonalChannel.Chat) = JSONObject().put(
        if (room.kind == PersonalChannel.Kind.GROUP) "group_id" else "user_id",
        requireNotNull(decimal(room.id)).toLong()
    )

    fun historyParams(room: PersonalChannel.Chat, anchor: String?): JSONObject =
        destination(room).put("message_type", if (room.kind == PersonalChannel.Kind.GROUP) "group" else "private")
            .put("count", PAGE_SIZE).apply {
                if (anchor != null) put("message_seq", requireNotNull(decimal(anchor, true)).toLong())
            }

    fun textParams(room: PersonalChannel.Chat, text: String): JSONObject {
        require(Outgoing.safe(text))
        val segment = JSONObject().put("type", "text").put("data", JSONObject().put("text", text))
        return destination(room).put("message", JSONArray().put(segment))
    }
}
