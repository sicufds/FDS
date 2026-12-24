package app.fds

import app.fds.tools.screen.HandClock
import app.fds.tools.screen.HandWatch
import app.fds.tools.screen.ScreenChange
import org.junit.Assert.*
import org.junit.Test

/** 人和 AI 一起用手机：什么时候算手还在屏幕上，画面变了没有，半路交接怎么说。 */
class HandTogetherTest {
    @Test fun theHandIsThoughtToStayForAMoment() {
        val c = HandClock(); assertFalse(c.busy(5_000_000)); c.touched(1000); assertTrue(c.busy(1000)); assertTrue(c.busy(1899)); assertFalse(c.busy(1900))
        assertTrue(c.since(1000)); assertTrue(c.since(900)); assertFalse(c.since(1001))
    }
    @Test fun scrollingKeepsItOnlyRightAfterATouch() {
        val c = HandClock(); c.scrolled(500); assertFalse("没碰过，是应用自己在滚", c.busy(500)); c.touched(1000); var t = 1000L
        while (t < 6900) { t += 300; c.scrolled(t) }
        assertTrue(c.busy(7000)); while (t < 20_000) { t += 300; c.scrolled(t) }; assertFalse("自动滚动的页面不能一直占着", c.busy(t))
    }
    @Test fun aRunningClockIsNotAChangedScreen() {
        fun s(p: String, vararg t: String) = ScreenChange.Snap(p, t.toList())
        assertTrue(HandWatch.same(s("a", "12:01", "发送"), s("a", "12:02", "发送"))); assertFalse(HandWatch.same(s("a", "发送"), s("a", "删除"))); assertFalse(HandWatch.same(s("a", "发送"), s("b", "发送"))); assertFalse(HandWatch.same(null, s("a")))
    }
    @Test fun takingOverStartsFromTheScreen() {
        assertTrue(Baton.take("").let { "先问我" in it && "先看现在的屏幕" in it }); assertTrue(Baton.take(" 把这张图发给小王 ").let { it.startsWith("把这张图发给小王") && "先问我" !in it })
    }
}
