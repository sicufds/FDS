package app.fds

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.TimeZone

/** 1.6.0 新加的 5 道体检题的检查。 */
class BenchMoreTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val sat = 1795888800000L // 2026-11-28 18:00 UTC，星期六

    @Test fun tenCases() {
        org.junit.Assert.assertEquals(10, Bench.CASES.size)
        org.junit.Assert.assertEquals(10, Bench.CASES.map { it.id }.toSet().size)
    }

    @Test fun clock() {
        val want = 20 * 60 + 25
        assertNull(Bench.checkClock("20:25", want))
        assertNull(Bench.checkClock("从 17:47 过 2 小时 38 分是 20：25", want))
        assertNotNull(Bench.checkClock("21:25", want))
        assertNotNull(Bench.checkClock("20:25 或 21:25", want))
        assertNotNull(Bench.checkClock("不知道", want))
    }

    @Test fun date() {
        assertNull(Bench.checkDate("再过 10 天是 12月8日 星期二", sat, sat, utc))
        assertNull(Bench.checkDate("12月 8日，周二", sat, sat, utc))
        assertNotNull(Bench.checkDate("12月8日 星期三", sat, sat, utc))
        assertNotNull(Bench.checkDate("12月7日 星期二", sat, sat, utc))
        // 跨了零点：第二天的答案也算对
        assertNull(Bench.checkDate("12月9日 星期三", sat, sat + 8 * 3600_000L, utc))
    }

    @Test fun calc2() {
        val acts = listOf("device.open_app calc", "screen.tap_keys")
        assertNull(Bench.checkCalc("显示 405", acts, "405"))
        assertNotNull(Bench.checkCalc("显示 135", acts, "405"))
        assertNotNull(Bench.checkCalc("405", listOf("calc.eval"), "405"))
    }

    @Test fun list() {
        assertNull(Bench.checkList("苹果\n葡萄\n橙子"))
        assertNotNull(Bench.checkList("苹果\n香蕉\n橙子"))
        assertNotNull(Bench.checkList("葡萄"))
        assertNotNull(Bench.checkList(null))
    }

    @Test fun wifi() {
        val acts = listOf("device.open_settings wifi", "screen.read")
        assertNull(Bench.checkWifi("WLAN 关着", acts, 0))
        assertNull(Bench.checkWifi("WLAN 开着", acts, 1))
        assertNotNull(Bench.checkWifi("WLAN 开着", acts, 0))
        assertNotNull(Bench.checkWifi("WLAN 关着", listOf("screen.read"), 0))
        assertNotNull(Bench.checkWifi("不确定", acts, 1))
        assertNull(Bench.checkWifi("随便", emptyList(), -1))
    }
}
