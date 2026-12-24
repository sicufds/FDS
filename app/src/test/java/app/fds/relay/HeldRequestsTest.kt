package app.fds.relay

import app.fds.ApprovalCard
import app.fds.core.cage.ToolEffects
import app.fds.relay.HeldRequests.State
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class HeldRequestsTest {
    @Volatile private var t = 0L
    private val h = HeldRequests({ t })
    private val card = ApprovalCard.Spec(ApprovalCard.TEMP, "测试", "推送")
    private val runs = AtomicInteger()
    private fun add(key: String = "k", owner: String = "ext:a", valid: () -> Boolean = { true }, run: (Int) -> Pair<Boolean, String> = { runs.incrementAndGet(); true to "完成$it" }) =
        h.add(owner, key, card, valid, run)

    @Test fun oneTapRunsItOnceAndTheAgentGetsTheResult() {
        val i = add()!!
        assertTrue(h.result("ext:a", i.id, 0).let { !it.first && "还没有回应" in it.second && "约 10 分钟" in it.second })
        assertEquals(0, runs.get())
        assertSame(i, h.answer(i.id, ApprovalCard.ALLOW)); assertEquals(1, runs.get())
        // 再点一次、换一个答案，都不会再执行
        assertNull(h.answer(i.id, ApprovalCard.ALLOW)); assertNull(h.answer(i.id, ApprovalCard.DENY)); assertNull(h.open(i.id)); assertEquals(1, runs.get())
        // 别的连接拿不到结果，也猜不到有没有这个请求
        assertEquals(false, h.result("ext:b", i.id, 0).first); assertTrue("没有" in h.result("ext:b", i.id, 0).second)
        // 没告诉它结果之前重复提交，给上一次的结果；告诉过之后就是新的操作
        assertSame(i, h.same("ext:a", "k")); assertEquals(true to "完成1", h.result("ext:a", i.id, 0)); assertNull(h.same("ext:a", "k"))
    }

    /** 手机里的智能体自己等：能看到还在不在等，别的来源看不到。 */
    @Test fun theTaskCanSeeWhetherItIsStillWaiting() {
        val i = add(owner = "task")!!
        assertSame(i, h.waiting("task")); assertNull(h.waiting("ext:a")); assertEquals(State.WAITING, h.state(i.id))
        h.answer(i.id, ApprovalCard.DENY); assertNull(h.waiting("task")); assertEquals(State.REFUSED, h.state(i.id))
        val x = add(owner = "task")!!; t += HeldRequests.KEEP_MS; assertEquals(State.EXPIRED, h.state(x.id)); assertNull(h.waiting("task"))
        t += HeldRequests.KEEP_MS + 1; assertNull(h.state(x.id))
    }

    @Test fun silenceNeverBecomesConsent() {
        val i = add()!!; t = HeldRequests.KEEP_MS - 1; assertNotNull(h.open(i.id)); t++
        assertNull(h.open(i.id)); assertNull(h.answer(i.id, ApprovalCard.ALLOW)); assertEquals(State.EXPIRED, i.state)
        assertTrue("已经作废" in h.result("ext:a", i.id, 0).second); assertEquals(0, runs.get())
        // 没有回应、认不出的答案，都不是同意
        for (c in listOf(ApprovalCard.DENY, ApprovalCard.UNANSWERED, 3, 99)) { val x = add("c$c")!!; h.answer(x.id, c); assertEquals(State.REFUSED, x.state); assertEquals(false to HeldRequests.REFUSED, h.result("ext:a", x.id, 0)) }
        assertEquals(0, runs.get())
    }

    @Test fun losingTheConnectionOrChangingPermissionsKillsIt() {
        var live = true; val i = add(valid = { live })!!; live = false
        assertNull(h.answer(i.id, ApprovalCard.ALLOW)); live = true
        // 作废就是作废，条件恢复也不会复活
        assertNull(h.answer(i.id, ApprovalCard.ALLOW)); assertEquals(0, runs.get())
        val w = add("w")!!; h.withdraw(w.id); assertNull(h.answer(w.id, ApprovalCard.ALLOW)); assertEquals(0, runs.get())
    }

    @Test fun oneAgentCannotFillTheNotificationShade() {
        repeat(3) { assertNotNull(add("k$it")) }; assertNull(add("k9")); assertNotNull(add("k9", "ext:b"))
        t = HeldRequests.KEEP_MS; assertNotNull(add("k9"))
    }

    @Test fun waitingAgentIsWokenAndTwoTapsAtOnceRunOnce() {
        val go = CountDownLatch(1); val i = add { runs.incrementAndGet(); go.await(5, TimeUnit.SECONDS); false to "没成功" }!!
        val taps = List(4) { Thread { h.answer(i.id, ApprovalCard.ALLOW) }.apply { start() } }
        while (runs.get() == 0) Thread.sleep(5)
        assertTrue(h.result("ext:a", i.id, 0).let { !it.first && "正在执行" in it.second }); assertSame(i, h.same("ext:a", "k"))
        var got: Pair<Boolean, String>? = null; val agent = Thread { got = h.result("ext:a", i.id, 60_000) }.apply { start() }
        go.countDown(); agent.join(5_000); taps.forEach { it.join(5_000) }
        assertEquals(false to "没成功", got); assertEquals(1, runs.get())
    }

    @Test fun anErrorWhileRunningIsReportedNotLost() {
        val i = add { error("坏了") }!!; h.answer(i.id, ApprovalCard.ALLOW)
        assertTrue(h.result("ext:a", i.id, 0).let { !it.first && "坏了" in it.second })
    }

    @Test fun onlyStepsThatStillMeanTheSameLaterAreKept() {
        fun ok(id: String) = HeldRequests.allowed(ToolEffects.of(id) { "" })
        for (id in listOf("gh.push", "gh.dispatch", "gh.pull", "fs.write", "fs.edit", "fs.move", "fs.delete", "code.exec", "web.download")) assertTrue(id, ok(id))
        for (id in listOf("screen.tap", "screen.type_text", "screen.read", "plan.run", "clipboard.read", "clipboard.write", "contacts.find", "notifications.read",
            "social.reply", "social.post", "sms.compose", "agent.spawn", "fds.task", "shizuku.force_stop", "root.shell", "trust.request", "没有这个工具")) assertFalse(id, ok(id))
    }

    @Test fun aChangedFileIsNoticed() {
        val f = java.io.File.createTempFile("held", ".txt"); val a = HeldStamp.file(f); f.writeText("x"); assertNotEquals(a, HeldStamp.file(f)); f.delete(); assertEquals("-", HeldStamp.file(f))
    }
}
