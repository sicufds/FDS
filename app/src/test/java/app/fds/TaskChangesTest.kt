package app.fds

import org.junit.Assert.assertEquals
import org.junit.Test

class TaskChangesTest {
    private fun t(id: String, time: Long, undone: Boolean = false, n: Int = 1) =
        UndoStore.Task(id, time, "x", MutableList(n) { UndoStore.Change("/a/f$it", "h", 10) }, undone)

    @Test fun onlyTasksInsideTheTurnAndNotUndone() {
        val all = listOf(t("old", 50), t("in", 150), t("undone", 160, undone = true), t("empty", 170, n = 0), t("late", 999))
        assertEquals(listOf("in"), TaskChanges.inWindow(all, 100, 200).map { it.id })
    }

    @Test fun externalAiChangesAreNotShownUnderTheChat() {
        val ext = UndoStore.Task("ext", 150, "x", mutableListOf(UndoStore.Change("/a/g", "h", 10)), remote = true)
        assertEquals(listOf("in"), TaskChanges.inWindow(listOf(t("in", 140), ext), 100, 200).map { it.id })
    }

    @Test fun summaryCountsDistinctFiles() {
        val s = TaskChanges.summary(listOf(t("a", 1, n = 2), t("b", 2, n = 2)))
        assert(s.startsWith("这次改了 2 个文件")) { s }
    }
}
