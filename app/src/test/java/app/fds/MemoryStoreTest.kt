package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MemoryStoreTest {
    private fun tempFile(): File {
        val f = File.createTempFile("fds-mem", ".json")
        f.delete()
        f.deleteOnExit()
        return f
    }

    @Test
    fun persistsRulesAndFacts() {
        val file = tempFile()
        val store = MemoryStore(file) { 1L }
        assertEquals(MemoryStore.AddResult.OK, store.addRule("不碰银行"))
        assertEquals(MemoryStore.AddResult.OK, store.addFactByAi("常用浏览器是 Chrome"))
        val again = MemoryStore(file) { 2L }
        assertEquals(1, again.rules().size)
        assertEquals(1, again.facts().size)
    }

    @Test
    fun aiCannotDeleteIronRules() {
        val store = MemoryStore(tempFile()) { 1L }
        store.addRule("不碰银行")
        val id = store.rules().first().id
        assertFalse(store.deleteFactByAi(id))
        assertEquals(1, store.rules().size)
        assertTrue(store.delete(id))
        assertEquals(0, store.rules().size)
    }

    @Test
    fun aiCanDeleteFacts() {
        val store = MemoryStore(tempFile()) { 1L }
        store.addFactByAi("喜欢深色模式")
        val id = store.facts().first().id
        assertTrue(store.deleteFactByAi(id))
    }

    @Test
    fun sensitiveTextIsRejectedForAi() {
        val store = MemoryStore(tempFile()) { 1L }
        assertEquals(MemoryStore.AddResult.SENSITIVE, store.addFactByAi("我的密码是 abc"))
        assertEquals(MemoryStore.AddResult.SENSITIVE, store.addFactByAi("卡号 6222021234567890123"))
        assertEquals(0, store.facts().size)
    }

    @Test
    fun aiSavingIsRateLimited() {
        val store = MemoryStore(tempFile()) { 1L }
        for (i in 1..MemoryStore.AI_MAX_PER_WINDOW) {
            assertEquals(MemoryStore.AddResult.OK, store.addFactByAi("事实$i"))
        }
        assertEquals(MemoryStore.AddResult.RATE_LIMITED, store.addFactByAi("事实多一条"))
    }

    @Test
    fun duplicatesAreIgnored() {
        val store = MemoryStore(tempFile()) { 1L }
        assertEquals(MemoryStore.AddResult.OK, store.addFactByAi("喜欢深色模式"))
        assertEquals(MemoryStore.AddResult.DUPLICATE, store.addFactByAi("喜欢深色模式"))
    }

    @Test fun factsAboutDifferentPeopleOrDaysAreBothKept() {
        val m = MemoryStore(java.io.File.createTempFile("facts", ".json").also { it.delete() })
        m.addFactByUser("用户妈妈对花生过敏，不能吃花生酱"); m.addFactByUser("用户爸爸对花生过敏，不能吃花生酱")
        m.addFactByUser("每周一早上提醒我开项目例会"); m.addFactByUser("每周二早上提醒我开项目例会")
        assertEquals(4, m.facts().size)
        // 同一件事换了说法，仍然用新的
        m.addFactByUser("每星期二早上提醒我开项目例会"); assertEquals(4, m.facts().size)
    }
}
