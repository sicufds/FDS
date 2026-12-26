package app.fds

import org.junit.Assert.assertEquals
import org.junit.Test

class TaskChangesTest {
    private fun t(id: String, time: Long, undone: Boolean = false, n: Int = 1) =
        UndoStore.Task(id, time, "x", MutableList(n) { UndoStore.Change("/a/f$it", "h", 10) }, undone, by = "local:d")

    @Test fun onlyTasksInsideTheTurnAndNotUndone() {
        val all = listOf(t("old", 50), t("in", 150), t("undone", 160, undone = true), t("empty", 170, n = 0), t("late", 999))
        assertEquals(listOf("in"), TaskChanges.inWindow(all, 100, 200, "local:d").map { it.id })
    }

    @Test fun externalAiChangesAreNotShownUnderTheChat() {
        val ext = UndoStore.Task("ext", 150, "x", mutableListOf(UndoStore.Change("/a/g", "h", 10)), remote = true, by = "local:d")
        assertEquals(listOf("in"), TaskChanges.inWindow(listOf(t("in", 140), ext), 100, 200, "local:d").map { it.id })
    }

    /** 真机反馈（1.9.320）：只聊天的智能体下面，冒出了插件和别的智能体改的文件。新对话的第一句尤其明显：它前面没有别的话，以前的改动全算进来了。 */
    @Test fun othersWorkingAtTheSameTimeAreNotShown() {
        fun by(id: String, who: String?) = UndoStore.Task(id, 150, "x", mutableListOf(UndoStore.Change("/a/$id", "h", 10)), by = who)
        val all = listOf(by("mine", "local:d"), by("other", "local:lumi"), by("plugin", "local:plugin:aim"), by("outside", "ext:abc"), by("old", null))
        assertEquals(listOf("mine"), TaskChanges.inWindow(all, 0, 999, "local:d").map { it.id })
        fun e(id: Int, who: String?, time: Long = 150) = UndoLog.Entry(id, time, "fs.write", "/a/$id", "$id", true, false, id, by = who)
        val log = listOf(e(1, "local:d"), e(2, "local:plugin:aim"), e(3, "ext:abc"), e(4, null), e(5, "local:d", 50))
        assertEquals("撤回也只撤自己的", listOf(1), UndoLog.ofTask(log, 100, "local:d").map { it.id })
    }

    @Test fun theDoerFollowsTheStepAndIsRestored() {
        assertEquals(null, Doer.now)
        Doer.run("local:d") { assertEquals("local:d", Doer.now); Doer.run("local:plugin:aim") { assertEquals("local:plugin:aim", Doer.now) }; assertEquals("local:d", Doer.now); Doer.run(null) { assertEquals(null, Doer.now) } }
        assertEquals(null, Doer.now)
    }

    @Test fun stepsStayWithTheirOwnTask() {
        TaskConsole.begin("让备用机回到桌面"); TaskConsole.addThought("先看看屏幕")
        assertEquals(listOf("先看看屏幕"), TaskConsole.thoughts("让备用机回到桌面")); assertEquals(emptyList<String>(), TaskConsole.thoughts("你好deepseek"))
    }

    @Test fun summaryCountsDistinctFiles() {
        val s = TaskChanges.summary(listOf(t("a", 1, n = 2), t("b", 2, n = 2)))
        assert(s.startsWith("这次改了 2 个文件")) { s }
    }
}
