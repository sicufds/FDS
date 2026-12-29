package app.fds

import app.fds.StatusBook.Book
import app.fds.StatusBook.Clues
import app.fds.StatusBook.Item
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusBookTest {
    private val good = listOf(Item("a11y", "无障碍服务", true, "正常"), Item("advanced", "高级权限", true, "正常"), Item("files", "所有文件访问", true, "已允许"), Item("sw_allow_read", "开关·读取屏幕", true, "开"))
    private fun with(id: String, state: String, ok: Boolean, broken: Boolean = false, fix: String = "") = good.map { if (it.id == id) it.copy(ok = ok, state = state, broken = broken, fix = fix) else it }
    private val t0 = 1_800_000_000_000L
    private val first = StatusBook.step(Book(), t0, good, HashMap(), Clues())
    /** 连着看几次，直到算数。 */
    private fun settle(b: Book, now: List<Item>, c: Clues = Clues()): Book { val w = HashMap<String, Pair<String, Int>>(); var x = b; repeat(5) { x = StatusBook.step(x, x.seen + 30_000, now, w, c) }; return x }

    @Test fun theFirstLookIsNotAChange() { assertTrue(first.changes.isEmpty()); assertEquals(4, first.items.size); assertEquals(first.changes, settle(first, good).changes) }

    @Test fun aShortDropIsNotAChange() { val w = HashMap<String, Pair<String, Int>>(); val off = with("advanced", "服务没有运行", false, true)
        var b = StatusBook.step(first, t0 + 1, off, w, Clues()); b = StatusBook.step(b, t0 + 2, off, w, Clues()); b = StatusBook.step(b, t0 + 3, good, w, Clues()); b = StatusBook.step(b, t0 + 4, off, w, Clues())
        assertTrue(b.changes.isEmpty()); assertEquals("正常", b.items["advanced"]!!.state) }

    @Test fun everyReasonIsKnownOrSaysItIsNot() {
        fun last(now: List<Item>, c: Clues = Clues()) = settle(first, now, c).changes.single()
        last(with("sw_allow_read", "关", false)).let { assertTrue(it.sure); assertTrue("在 FDS 里改的" in it.why); assertEquals("开", it.from) }
        last(with("files", "没有允许", false)).let { assertFalse(it.sure); assertTrue("分不出来" in it.why) }
        val shell = with("advanced", "服务没有运行", false, true)
        assertTrue("手机重启过" in last(shell, Clues(rebooted = true, shell = "上次在 1 点断开")).why); assertEquals("上次在 1 点断开", last(shell, Clues(shell = "上次在 1 点断开")).why)
        assertTrue("USB" in last(shell, Clues(usb = false)).why); last(shell).let { assertFalse(it.sure); assertTrue("没有找到线索" in it.why) }
        val a11y = with("a11y", "开关开着，服务停了", false, true)
        last(a11y, Clues(updated = "1.9.341")).let { assertFalse(it.sure); assertTrue("更新到 1.9.341" in it.why) }; assertTrue("系统停掉了服务" in last(a11y).why)
        assertTrue("分不出来" in last(with("a11y", "没开", false)).why)
    }

    @Test fun theReportSaysNowBeforeWhenAndWhy() {
        val off = with("advanced", "服务没有运行", false, true, "请用户重新启动"); val b = settle(first, off, Clues(rebooted = true)); val s = StatusBook.text(b, off, "FDS", false)
        for (x in listOf("【不正常】1 项", "高级权限：服务没有运行。上次：正常。变化时间：", "原因：手机重启过", "恢复：请用户重新启动", "【没开】没有", "正常 → 服务没有运行", "这里只能看")) assertTrue("$x\n$s", x in s)
        assertTrue("【不正常】没有" in StatusBook.text(first, good, "FDS", false)); assertTrue("还在核对" in StatusBook.text(first, off, "FDS", false))
        // 用户自己关掉的开关不算故障；授权被收回要说
        val sw = with("sw_allow_read", "关", false); assertTrue("【没开】开关·读取屏幕" in StatusBook.text(settle(first, sw), sw, "", false)); val files = with("files", "没有允许", false); assertTrue("推测：" in StatusBook.text(settle(first, files), files, "", false))
    }

    @Test fun theBookSurvivesARestartAndABrokenFileStartsOver() {
        val b = settle(first, with("files", "没有允许", false)).copy(boot = 7, version = "1.9.341"); assertEquals(b, StatusBook.read(StatusBook.write(b)))
        for (s in listOf("", "{}", "不是", """{"items":{},"changes":[[1]]}""")) assertEquals(Book(), StatusBook.read(s))
    }

    @Test fun onlyTheLatestChangesAreKept() { var b = first; repeat(100) { i -> b = StatusBook.step(b, t0 + 1 + i, with("sw_allow_read", if (i % 2 == 0) "关" else "开", i % 2 != 0), HashMap(), Clues()) }
        assertEquals(80, b.changes.size); assertTrue("更早的还有 70 条" in StatusBook.text(b, good, "", false)); assertFalse("更早的" in StatusBook.text(b, good, "", true)) }
}
