package app.fds

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Ver198Test {
    private val zone = TimeZone.getTimeZone("Europe/Rome")
    private fun at(h: Int, m: Int): Long = Calendar.getInstance(zone).apply { set(2026, 10, 30, h, m, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis

    @Test
    fun relativeTimesAreComputed() {
        // 体检挂掉的那题：21:59 再过 45 分钟，模型说 23:45
        assertTrue(TimeSense.relHints("现在几点？再过 45 分钟是几点？", at(21, 59), zone).contains("22:44"))
        assertTrue(TimeSense.relHints("如果现在是 17:47，再过 2 小时 38 分钟是几点", at(9, 0), zone).contains("从 17:47 过 2 小时 38 分钟 是 20:25"))
        assertTrue(TimeSense.relHints("再过 10 天是几月几号", at(12, 0), zone).contains("12月10日 星期四"))
        assertTrue(TimeSense.relHints("两小时后叫我", at(23, 30), zone).contains("明天 01:30"))
        assertEquals("", TimeSense.relHints("你好", at(12, 0), zone))
        assertEquals("", TimeSense.relHints("我 3 天前买的", at(12, 0), zone))
    }
}
