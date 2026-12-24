package app.fds
import org.junit.Assert.*
import org.junit.Test

class TaskRollbackTest {
    private val entries = listOf(4 to 3, 3 to 3, 2 to 2, 1 to 1)
    private val ids = setOf(1,2,3,4)
    @Test fun groupedOnceAndBackupsProtected() {
        val calls = mutableListOf<Int>()
        val r = TaskRollback.run(entries, ids) { id, keep ->
            calls.add(id)
            assertEquals((1..id).toSet(), keep)
            null
        }
        assertTrue(r.complete)
        assertEquals(listOf(4,2,1), calls)
    }
    @Test fun stopBeforeEarlierChanges() {
        val r = TaskRollback.run(entries, ids) { id, _ ->
            when(id) { 4 -> null; 2 -> "备份缺失"; else -> throw AssertionError() }
        }
        assertFalse(r.complete)
        assertTrue(r.message.contains("剩余 2 处"))
    }
    @Test fun staleEmptyAndException() {
        assertFalse(TaskRollback.run(entries, setOf(3)) { _,_ -> throw AssertionError() }.complete)
        assertFalse(TaskRollback.run(emptyList(), emptySet()) { _,_ -> throw AssertionError() }.complete)
        assertFalse(TaskRollback.run(entries, ids) { _,_ -> error("IO") }.complete)
    }
}