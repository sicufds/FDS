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

    @Test fun unverifiedIdentityOnlyAllowsProfileNavigation() {
        val task = t.copy(kinds = DutyKind.values().toSet(), reply = DutyReply.REPLY)
        for (label in listOf("我", "我的", "个人中心", "返回"))
            assertTrue(label, DutyRules.canTap(task, label, false, false, false))
        for (label in listOf("私信", "小明，2条未读消息", "评论", "回复", "发送"))
            assertFalse(label, DutyRules.canTap(task, label, false, false, false))
    }

    @Test fun verifiedNavigationRespectsAssignedKinds() {
        val comments = t.copy(kinds = setOf(DutyKind.COMMENTS))
        assertTrue(DutyRules.canTap(comments, "评论", true, false, false))
        for (kind in listOf(DutyKind.DM, DutyKind.MESSAGES)) {
            val chat = t.copy(kinds = setOf(kind))
            assertFalse(DutyRules.canTap(chat, "评论", true, false, false))
            for (label in listOf("私信", "小明，2条未读消息")) {
                assertTrue(label, DutyRules.canTap(chat, label, true, false, false))
                assertFalse(label, DutyRules.canTap(comments, label, true, false, false))
            }
        }
    }

    @Test fun existingUnstagedDraftBlocksActionsInEveryMode() {
        for (mode in DutyReply.values()) {
            val task = t.copy(reply = mode, kinds = DutyKind.values().toSet())
            for (label in listOf("评论", "回复", "发送"))
                assertFalse(label, DutyRules.canTap(task, label, true, true, false))
        }
    }

    @Test fun sendRequiresVerifiedNonPersonalReplyTaskWithStagedInput() {
        for (mode in DutyReply.values()) {
            val task = t.copy(reply = mode)
            assertEquals(mode == DutyReply.REPLY, DutyRules.canTap(task, "发送", true, true, true))
            assertFalse(DutyRules.canTap(task.copy(account = "self:qq"), "发送", true, true, true))
            assertFalse(DutyRules.canTap(task, "发送", false, true, true))
            assertFalse(DutyRules.canTap(task, "发送", true, false, true))
            assertFalse(DutyRules.canTap(task, "发送", true, true, false))
        }
    }

    @Test fun personalAssignmentNeverGrantsSendPermission() {
        val mine = t.copy(account = "self:video")
        assertNull(DutyRules.conflict(emptyList(), mine))
        assertNull(DutyRules.conflict(emptyList(), mine.copy(reply = DutyReply.DRAFT)))
        assertNotNull(DutyRules.conflict(emptyList(), mine.copy(reply = DutyReply.REPLY)))
        assertNotNull(DutyRules.conflict(listOf(mine), mine.copy(id = "other", role = "another")))
    }

    /** 每日任务只约束自己的智能体，同时在跑的插件、其他智能体和外部 AI 不受影响。 */
    @Test fun fenceOnlyGovernsItsOwnAgent() {
        assertTrue(DutyFence.governs(t, Principals.localId("agent")))
        for (other in listOf("local:plugin:demo", Principals.localId("other"), "ext:a", "device:b")) assertFalse(other, DutyFence.governs(t, other))
    }

    /** 底栏按钮：能点的是外层，文字在里层，外层还带着同名描述。 */
    @Test fun labelInsideAButtonFindsThatButton() {
        class N(val up: N?, val click: Boolean)
        fun find(vararg l: N) = app.fds.tools.screen.TapTool.singleTarget(l.toList(), { it.up }, { it.click })?.second
        val page = N(null, false); val tab = N(page, true); val text = N(N(tab, false), false); val title = N(page, false); val other = N(page, true)
        assertSame(tab, find(text)); assertSame(tab, find(tab, text)); assertSame(tab, find(title, text))
        assertNull(find(text, other)); assertNull(find(title)); assertNull(find())
        assertNull(find(N(N(N(N(N(tab, false), false), false), false), false)))
    }
}
