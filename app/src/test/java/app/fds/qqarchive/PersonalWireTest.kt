package app.fds.qqarchive

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PersonalWireTest {
    private val me = "1234567"
    private val peer = "2345678"
    private val group = PersonalChannel.Chat(PersonalChannel.Kind.GROUP, "3456789", "Group")
    private val direct = PersonalChannel.Chat(PersonalChannel.Kind.DIRECT, peer, "Contact")
    private val time = 1700000000L

    private fun msg(id: Int = 42, author: String = peer, at: Long = time): JSONObject = JSONObject()
        .put("post_type", if (author == me) "message_sent" else "message")
        .put("message_type", "private").put("self_id", me.toLong())
        .put("message_id", id).put("time", at).put("user_id", author)
        .put("message", "Hi").put("sender", JSONObject().put("user_id", author).put("nickname", "Name"))

    private fun data(vararg items: JSONObject): JSONObject = JSONObject().put("messages",
        JSONArray().apply { for (item in items) put(item) })

    private fun parse(o: JSONObject, history: Boolean = false) =
        PersonalWire.event(o, me, direct, history)

    private fun rejects(block: () -> Unit) {
        try {
            block()
            fail("Expected invalid input to be rejected")
        } catch (_: IllegalArgumentException) { }
    }

    @Test fun directIncomingKeepsIdentityAndConvertsSeconds() {
        val row = requireNotNull(parse(msg(-9)))
        assertEquals("-9", row.id)
        assertEquals(time * 1000L, row.sentAt)
        assertEquals(peer, row.author)
        assertEquals("Name", row.nickname)
        assertEquals("Hi", row.body)
        assertTrue(row.chat.same(direct))
    }

    @Test fun wrongAccountStopsAndMissingAccountIsOnlyValidInHistory() {
        rejects { parse(msg().put("self_id", peer)) }
        rejects { PersonalWire.page(data(msg()).put("self_id", peer), me, direct, null) }
        val row = msg().apply { remove("self_id"); remove("post_type") }
        assertNull(parse(row))
        assertEquals(peer, parse(row, history = true)?.author)
        assertNull(parse(row.put("post_type", "notice"), history = true))
    }

    @Test fun selfSentRequiresAnExplicitMatchingRecipient() {
        val own = msg(author = me)
        assertNull(parse(own))
        assertNull(parse(own.put("user_id", peer)))
        assertEquals(me, parse(own.put("peer_id", peer))?.author)
        assertNull(parse(own.put("target_id", "5555555")))
        assertNull(parse(own.put("target_id", peer).put("peer_id", "5555555")))
        val old = msg(author = me).apply { remove("self_id"); remove("post_type") }
        assertNull(parse(old, true))
        assertEquals(me, parse(old.put("target_id", peer), true)?.author)
    }

    @Test fun unrelatedConversationsAndMislabelledEventsAreSkipped() {
        assertNull(parse(msg(author = "4567890")))
        assertNull(parse(msg().put("target_id", "4567890")))
        assertNull(parse(msg().put("peer_id", "4567890")))
        assertNull(parse(msg().put("group_id", group.id)))
        assertNull(parse(msg().put("post_type", "message_sent")))
        assertNull(parse(msg().put("message_type", "group")))
        assertNull(parse(msg().apply { remove("sender") }))
    }

    @Test fun groupNeedsExactGroupAndPrefersAValidCard() {
        val row = msg().put("message_type", "group").put("group_id", group.id)
        row.getJSONObject("sender").put("card", "Card")
        assertEquals("Card", PersonalWire.event(row, me, group, false)?.nickname)
        row.getJSONObject("sender").put("card", "\u202eUnsafe")
        assertEquals("Name", PersonalWire.event(row, me, group, false)?.nickname)
        assertNull(PersonalWire.event(row.put("group_id", 1), me, group, false))
    }

    @Test fun attachmentsKeepTypeAndCaptionOnly() {
        val segments = JSONArray()
        for (type in listOf("image", "video", "file")) segments.put(JSONObject().put("type", type)
            .put("data", JSONObject().put("url", "https://invalid.example/private")))
        segments.put(JSONObject().put("type", "text").put("data", JSONObject().put("text", "Caption")))
        assertEquals("[图片][视频][文件]Caption", parse(msg().put("message", segments))?.body)
        assertEquals("[图片]Caption", parse(msg().put("message", "[CQ:image,file=secret]Caption"))?.body)
        assertNull(parse(msg().put("message", "[CQ:image,file=secret")))
        assertNull(parse(msg().put("message", JSONArray().put(JSONObject().put("type", "unsupported")))))
    }

    @Test fun badIdsTimesAndExcessiveBodiesAreSkipped() {
        for (id in listOf(0, "0", "012", "1.5", 1.5, " 7 ", "18446744073709551615"))
            assertNull(parse(msg().put("message_id", id)))
        for (stamp in listOf(-1L, 0L, time * 1000L))
            assertNull(parse(msg().put("time", stamp)))
        assertNull(parse(msg().put("message", "x".repeat(65537))))
        assertNull(parse(msg().put("message", "  ")))
        assertNull(parse(msg().put("message", JSONArray().put(JSONObject().put("type", "text")))))
    }

    @Test fun historySortsByTimeSkipsOverlapsAndUsesOldestId() {
        val input = data(msg(22), msg(-8, at = time - 5), msg(12, at = time - 3),
            msg(-8, at = time - 5), msg(66, "9876543"))
        val page = PersonalWire.page(input, me, direct, "22")
        assertEquals(listOf("-8", "12"), page.rows.map { it.id })
        assertEquals("-8", page.older)
        assertEquals(3, page.skipped)
        assertNull(PersonalWire.page(input, me, direct, "-8").older)
        assertNull(PersonalWire.page(data(), me, direct, null).older)
    }

    @Test fun conflictingOrOversizeHistoryPagesFailBeforeMerge() {
        rejects { PersonalWire.page(data(msg(), msg().put("message", "changed")), me, direct, null) }
        rejects { PersonalWire.page(data(*Array(21) { msg(it + 1) }), me, direct, null) }
        rejects { PersonalWire.page(JSONObject(), me, direct, null) }
    }

    @Test fun historyParamsUseOnlyTheSelectedKindAndNumericCursor() {
        val directParams = PersonalWire.historyParams(direct, null)
        assertEquals(20, directParams.getInt("count"))
        assertEquals(peer.toLong(), directParams.getLong("user_id"))
        assertFalse(directParams.has("group_id"))
        assertFalse(directParams.has("message_seq"))
        val groupParams = PersonalWire.historyParams(group, "-32")
        assertEquals("group", groupParams.getString("message_type"))
        assertEquals(-32L, groupParams.getLong("message_seq"))
        assertEquals(group.id.toLong(), groupParams.getLong("group_id"))
        assertFalse(groupParams.has("user_id"))
    }

    @Test fun outgoingIsOneLiteralTextSegmentAndUsesExistingSafetyChecks() {
        val text = "Hi [CQ:at,qq=all]"
        val params = PersonalWire.textParams(direct, text)
        val message = params.getJSONArray("message")
        assertEquals(1, message.length())
        assertEquals("text", message.getJSONObject(0).getString("type"))
        assertEquals(text, message.getJSONObject(0).getJSONObject("data").getString("text"))
        assertFalse(params.has("group_id"))
        assertEquals(peer.toLong(), params.getLong("user_id"))
        assertEquals(group.id.toLong(), PersonalWire.textParams(group, "Hi").getLong("group_id"))
        rejects { PersonalWire.textParams(direct, " ") }
        rejects { PersonalWire.textParams(group, "验证码 123456") }
    }
}
