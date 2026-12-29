package app.fds

import org.junit.Assert.*
import org.junit.Test

/** 第二轮审计 01、06：定时任务在真的做完之前，记录不能消失。 */
class SchedTest {
    private val hour = 3_600_000L
    private fun t(daily: Boolean, at: Long, begun: Long = 0, on: Boolean = true) = SchedTask(1, 8, 0, daily, "查天气", on, at = at, begun = begun)

    @Test fun aTaskCutOffHalfwayIsKeptAndNotRepeated() {
        val now = System.currentTimeMillis()
        val once = Sched.afterRestart(t(false, now - 5000, begun = now - 4000), now)
        assertFalse(once.enabled); assertEquals(0L, once.begun); assertTrue(once.said, "执行过程中" in once.said); assertEquals(0L, Sched.ring(once, now))
        val daily = Sched.afterRestart(t(true, now - 5000, begun = now - 4000), now)
        assertTrue(daily.enabled); assertTrue(daily.at > now); assertEquals(daily.at, Sched.ring(daily, now)); assertTrue("执行过程中" in daily.said)
        // 再启动一次，不会再报一遍，也不会变
        assertEquals(once, Sched.afterRestart(once, now)); assertEquals(daily.said, Sched.afterRestart(daily, now).said)
    }

    @Test fun aMissedOneIsMadeUpOrExplained() {
        val now = System.currentTimeMillis()
        // 开机晚了两小时：都补上，一分钟后开始
        for (d in listOf(true, false)) { val a = Sched.afterRestart(t(d, now - 2 * hour), now); assertEquals(t(d, now - 2 * hour), a); assertEquals(now + 60_000, Sched.ring(a, now)) }
        // 每天的晚太久就等明天；只做一次的多等一阵，再晚就停着等用户决定
        val daily = Sched.afterRestart(t(true, now - 4 * hour), now); assertTrue(daily.at > now && daily.enabled && "未执行" in daily.said)
        assertTrue(Sched.afterRestart(t(false, now - 4 * hour), now).said.isEmpty())
        val once = Sched.afterRestart(t(false, now - 13 * hour), now); assertFalse(once.enabled); assertTrue("未执行" in once.said)
        assertFalse(Sched.tooLate(t(true, 0), now))
        // 马上就到的不会被算成明天；旧版本的记录补上时间；停着的不动
        assertEquals(now + 3000, Sched.afterRestart(t(false, now + 3000), now).at); assertTrue(Sched.afterRestart(t(true, 0), now).at > now)
        assertEquals(t(false, 1, on = false), Sched.afterRestart(t(false, 1, on = false), now))
    }

    @Test fun oneBrokenRecordDoesNotTakeTheOthersWithIt() {
        val a = SchedTask(1, 8, 0, false, "甲", true, at = 5, begun = 6, said = "没钥匙"); val b = SchedTask(2, 9, 30, true, "乙", false)
        assertEquals(listOf(a, b), Sched.parse(Sched.encode(listOf(a, b))))
        val mixed = """[{"id":1,"h":8,"m":0,"text":"旧的"},{"id":"x"},7,{"id":3,"h":99,"m":0,"text":"坏"},{"id":4,"h":7,"m":5,"daily":false,"text":"好"},{"id":5,"h":7,"m":5,"text":"回放","mac":3}]"""
        assertEquals(listOf(1, 4), Sched.parse(mixed).map { it.id }); assertTrue(Sched.parse(mixed)[0].let { it.daily && it.enabled && it.at == 0L }); assertTrue(Sched.parse("坏的").isEmpty())
    }
}
