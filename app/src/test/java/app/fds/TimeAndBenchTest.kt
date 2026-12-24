package app.fds

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class TimeSenseTest {
    private val zone = TimeZone.getTimeZone("Europe/Rome")

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int): Long =
        Calendar.getInstance(zone).apply { clear(); set(y, mo - 1, d, h, mi, 0) }.timeInMillis

    @Test fun nowSaysDateWeekdayAndPartOfDay() {
        assertEquals("2026年11月28日 星期六 上午 10:05", TimeSense.now(at(2026, 11, 28, 10, 5), zone))
        assertEquals("深夜", TimeSense.period(2))
        assertEquals("晚上", TimeSense.period(22))
    }

    @Test fun agoSoundsLikeAPerson() {
        val now = at(2026, 11, 28, 11, 0)
        assertEquals("刚刚", TimeSense.ago(now - 20_000, now, zone))
        assertEquals("25 分钟前", TimeSense.ago(now - 25 * 60_000L, now, zone))
        assertEquals("昨天 22:10", TimeSense.ago(at(2026, 11, 27, 22, 10), now, zone))
        assertEquals("5 天前（11月23日）", TimeSense.ago(at(2026, 11, 23, 9, 0), now, zone))
    }

    @Test fun headerMentionsALongGapOnly() {
        val now = at(2026, 11, 28, 11, 0)
        assertEquals("【现在】2026年11月28日 星期六 上午 11:00\n", TimeSense.header(now - 10 * 60_000L, now, zone))
        assertTrue(TimeSense.header(now - 13 * 3_600_000L, now, zone).contains("距离上次和用户说话过了 13 小时"))
        assertEquals("4 分 10 秒", TimeSense.span(250_000))
    }

    @Test fun agendaSaysWhenAndHowLongUntil() {
        val now = at(2026, 11, 28, 13, 0)
        assertEquals("15:00 开会（还有 2 小时）", TimeSense.agendaLine("开会", at(2026, 11, 28, 15, 0), now, zone))
        assertEquals("明天 09:30 看牙（还有 20 小时 30 分）", TimeSense.agendaLine("看牙", at(2026, 11, 29, 9, 30), now, zone))
        assertTrue(TimeSense.header(null, now, zone, listOf("15:00 开会（还有 2 小时）")).contains("【接下来的日程】15:00 开会"))
    }
}

class BenchTest {
    private val zone = TimeZone.getTimeZone("Europe/Rome")

    @Test fun timeAnswerMustBe45MinutesLater() {
        val start = Calendar.getInstance(zone).apply { clear(); set(2026, 10, 28, 11, 1, 0) }.timeInMillis
        assertNull(Bench.checkTime("11:46", start, start + 30_000, zone))
        assertNotNull(Bench.checkTime("12:30", start, start + 30_000, zone))
        assertNotNull(Bench.checkTime("我不知道", start, start + 30_000, zone))
    }

    @Test fun calculatorMustReallyBeTapped() {
        val tapped = listOf("device.open_app {\"package\":\"com.x.calculator\"} → 成功", "screen.tap {\"text\":\"=\"} → 成功")
        assertNull(Bench.checkCalc("结果是 4,736", tapped))
        assertNotNull(Bench.checkCalc("4736", listOf("calc.eval → 成功")))
        assertNotNull(Bench.checkCalc("4737", tapped))
    }

    @Test fun batteryAndHours() {
        assertNull(Bench.checkBattery("电量 85%，还能用约 12.1 小时", 85))
        assertNotNull(Bench.checkBattery("电量 60%，还能用约 8.6 小时", 85))
        assertNotNull(Bench.checkBattery("电量 85%，还能用约 10 小时", 85))
    }

    @Test fun otherChecksAndSaving() {
        assertNull(Bench.checkWeb("标题是 Example Domain"))
        assertNull(Bench.checkFile("2026-11-28\n", "2026-11-28"))
        assertNotNull(Bench.checkFile(null, "2026-11-28"))
        val run = Bench.Run(1L, "DeepSeek", listOf(Bench.Result("time", "时间观念", true, "", 0, 1200, 4)))
        val back = Bench.parse(Bench.encode(listOf(run)))
        assertEquals(1, back.single().passed)
        assertEquals(1200L, back.single().results.single().tokens)
        assertTrue(Bench.isBench(Bench.TAG + "x"))
    }
}

class LaterTest {
    @Test fun limitsAreEnforced() {
        assertNull(Later.refuse(0, 0, 10))
        assertNotNull(Later.refuse(3, 0, 10))
        assertNotNull(Later.refuse(0, 10, 10))
        assertNotNull(Later.refuse(0, 0, 0))
        assertNotNull(Later.refuse(0, 0, 721))
    }

    @Test fun nightIsMovedToMorning() {
        val c = Calendar.getInstance().apply { set(2026, 10, 28, 23, 40, 0) }
        val moved = Calendar.getInstance().apply { timeInMillis = Later.awake(c.timeInMillis) }
        assertEquals(29, moved.get(Calendar.DAY_OF_MONTH))
        assertEquals(7, moved.get(Calendar.HOUR_OF_DAY))
        val day = Calendar.getInstance().apply { set(2026, 10, 28, 15, 0, 0) }.timeInMillis
        assertEquals(day, Later.awake(day))
    }

    @Test fun itemsSurviveSaving() {
        val back = Later.parse(Later.encode(listOf(Later.Item(1, 100L, "看下载好了没", "下载电影"))))
        assertEquals("看下载好了没", back.single().note)
        assertTrue(Later.goal(back.single(), 200L).startsWith(Later.TAG))
    }
}
