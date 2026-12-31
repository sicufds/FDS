package app.fds

import java.util.Calendar
import org.junit.Assert.*
import org.junit.Test

class DutyRulesTest {
    private val t = Duty("task", "agent", "account", 7L, 9, 15, setOf(DutyKind.DM),
        DutyReply.SUMMARY, "", true, revision = "r1", nick = "Alice")

    private fun local(hour: Int, minute: Int, tomorrow: Boolean = false) = Calendar.getInstance().run {
        clear()
        set(2026, Calendar.DECEMBER, 31, hour, minute)
        if (tomorrow) add(Calendar.DATE, 1)
        timeInMillis
    }

    @Test fun nextIsStrictlyFutureAndRespectsAlreadyClaimedDay() {
        val today = local(9, 15)
        val tomorrow = local(9, 15, true)
        assertEquals(today, DutyRules.next(t, today - 1))
        assertEquals(tomorrow, DutyRules.next(t, today))
        assertEquals(tomorrow, DutyRules.next(t, local(23, 59)))
        // A clock adjustment after claiming today's slot must not replay it.
        assertEquals(tomorrow, DutyRules.next(t.copy(day = DutyRules.day(today)), local(8, 0)))
    }

    @Test fun retriesStopAfterThreeHoursAtMidnightOrAfterClaim() {
        val due = t.copy(next = local(9, 15))
        assertFalse(DutyRules.expired(due, local(12, 15)))
        assertTrue(DutyRules.expired(due, local(12, 15) + 1))
        assertTrue(DutyRules.expired(due.copy(day = DutyRules.day(due.next)), due.next))
        assertTrue(DutyRules.expired(t.copy(next = local(23, 59)), local(0, 0, true)))
    }

    @Test fun oneOwnerCanHaveSeveralSlotsButNoOverlappingKinds() {
        val saved = listOf(t)
        val second = t.copy(id = "second")
        assertNull(DutyRules.conflict(saved, t.copy(note = "edited")))
        assertNull(DutyRules.conflict(saved, second.copy(hour = 20)))
        assertNull(DutyRules.conflict(saved, second.copy(kinds = setOf(DutyKind.COMMENTS))))
        assertNotNull(DutyRules.conflict(saved, second.copy(kinds = t.kinds + DutyKind.COMMENTS)))
        assertNotNull(DutyRules.conflict(saved, second.copy(role = "other", hour = 20)))
        assertNull(DutyRules.conflict(saved, second.copy(role = "other", account = "other")))
    }

    @Test fun invalidSettingsAndAdditionalSlotsAtCapacityAreRejected() {
        for (invalid in listOf(t.copy(hour = 24), t.copy(minute = -1),
            t.copy(kinds = emptySet()), t.copy(note = "x".repeat(141)))) {
            assertNotNull(DutyRules.conflict(emptyList(), invalid))
        }
        val full = List(32) { t.copy(id = "slot$it", minute = it) }
        assertNotNull(DutyRules.conflict(full, t.copy(hour = 18)))
        assertNull(DutyRules.conflict(full, full.first().copy(note = "x".repeat(140))))
    }

    @Test fun accountRecreationAndNicknameChangeInvalidateTheBinding() {
        assertTrue(DutyRules.match(t, t.account, t.created, t.nick))
        assertFalse(DutyRules.match(t, "other", t.created, t.nick))
        assertFalse(DutyRules.match(t, t.account, t.created + 1, t.nick))
        assertFalse(DutyRules.match(t, t.account, t.created, "Bob"))
        assertFalse(DutyRules.match(t.copy(created = 0), t.account, 0, t.nick))
    }

    @Test fun stalePausedDeletedOrUnversionedTasksCannotContinue() {
        assertTrue(DutyRules.same(t, t.copy(status = "running")))
        assertFalse(DutyRules.same(t, t.copy(enabled = false)))
        assertFalse(DutyRules.same(t, t.copy(revision = "r2")))
        assertFalse(DutyRules.same(t, t.copy(id = "other")))
        assertFalse(DutyRules.same(t, null))
        val blank = t.copy(revision = "")
        assertFalse(DutyRules.same(blank, blank))
    }

    @Test fun navigationAndReplyPermissionsAreSeparate() {
        assertTrue(DutyRules.tapAllowed("私信", false))
        assertTrue(DutyRules.tapAllowed("收到的评论", false))
        for (action in listOf("回复", "发送", "Send")) {
            assertFalse(DutyRules.tapAllowed(action, false))
            assertTrue(DutyRules.tapAllowed(action, true))
        }
        for (action in listOf("", "12", "发送红包", "删除", "回复\n发送", "https://example.com")) {
            assertFalse(DutyRules.tapAllowed(action, true))
        }
    }

    @Test fun onlyExplicitUnreadRowsAreCandidates() {
        assertTrue(DutyRules.inboxRow("小明，2条未读消息"))
        assertTrue(DutyRules.inboxRow("Alice 3 unread messages"))
        for (text in listOf("发红包，2条未读消息", "https://t，1条未读消息", "删除消息", "Alice"))
            assertFalse(DutyRules.inboxRow(text))
    }
}
