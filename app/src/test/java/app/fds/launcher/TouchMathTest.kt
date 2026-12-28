package app.fds.launcher

import app.fds.launcher.TouchMath.Merge.Act
import app.fds.launcher.TouchMath.P
import org.junit.Assert.*
import org.junit.Test

class TouchMathTest {
    private val list = """add device 1: /dev/input/event3
  name:     "gpio-keys"
  events:
    KEY (0001): KEY_VOLUMEDOWN        KEY_POWER
  input props:
    <none>
add device 2: /dev/input/event2
  name:     "touchpanel"
  events:
    KEY (0001): BTN_TOOL_FINGER       BTN_TOUCH
    ABS (0003): ABS_MT_SLOT           : value 3, min 0, max 9, fuzz 0, flat 0, resolution 0
                ABS_MT_TOUCH_MAJOR    : value 0, min 0, max 255, fuzz 0, flat 0, resolution 0
                ABS_MT_POSITION_X     : value 0, min 0, max 10799, fuzz 0, flat 0, resolution 0
                ABS_MT_POSITION_Y     : value 0, min 0, max 23999, fuzz 0, flat 0, resolution 0
                ABS_MT_TRACKING_ID    : value 0, min 0, max 65535, fuzz 0, flat 0, resolution 0
  input props:
    INPUT_PROP_DIRECT
add device 3: /dev/input/event1
  name:     "pen"
  events:
    ABS (0003): ABS_X                 : value 0, min 0, max 1, fuzz 0, flat 0, resolution 0
  input props:
    INPUT_PROP_DIRECT
"""
    @Test fun findsTheTouchScreenOnly() { assertEquals(listOf(TouchMath.Panel("/dev/input/event2", 0, 10799, 0, 23999, 3)), TouchMath.panels(list))
        assertEquals("有的手机不写明是触摸屏", 1, TouchMath.panels(list.replace("INPUT_PROP_DIRECT", "<none>")).size); assertTrue("触摸板不算", TouchMath.panels(list.replace("INPUT_PROP_DIRECT", "INPUT_PROP_POINTER")).isEmpty()); assertTrue(TouchMath.panels("").isEmpty()) }

    @Test fun aScreenMarkedAsBothIsStillAScreen() = assertEquals(1, TouchMath.panels(list.replace("    INPUT_PROP_DIRECT", "    INPUT_PROP_POINTER\n    INPUT_PROP_DIRECT")).size)

    @Test fun saysWhyNoScreenCouldBeRead() {
        val no = "could not open /dev/input/event2, Permission denied\n"
        TouchMath.why(no + no, emptyList()).let { assertTrue(it, "不让" in it && "被拒绝 2 个" in it) }
        TouchMath.why("", emptyList()).let { assertTrue(it, "能看到 0 个" in it) }
        TouchMath.why(list, listOf("open failed: EACCES (Permission denied)")).let { assertTrue(it, "认出了" in it && "EACCES" in it) }
        TouchMath.why(list.replace("ABS_MT_SLOT ", "ABS_X "), emptyList()).let { assertTrue(it, "touchpanel 缺 ABS_MT_SLOT" in it && "认不出" in it) }
        TouchMath.why(list.replace("INPUT_PROP_DIRECT", "INPUT_PROP_POINTER"), emptyList()).let { assertTrue(it, "触摸板" in it) }
        TouchMath.why(list.replace("ABS_MT_", "ABS_"), emptyList()).let { assertTrue(it, "gpio-keys" in it && "没有找到" in it) }
        // 传回去的那条线最多 1000 字节
        assertTrue(TouchMath.why(list.replace("ABS_MT_SLOT ", "ABS_X ").repeat(9), emptyList()).take(300).toByteArray().size <= 1000)
    }

    @Test fun rawPlacesBecomeScreenPlacesHoweverThePhoneIsTurned() {
        val p = TouchMath.Panel("x", 0, 10799, 0, 23999); fun at(turn: Int) = p.at(2700, 18000, 1080, 2400, turn).let { Math.round(it.x) to Math.round(it.y) }
        assertEquals(270 to 1800, at(0)); assertEquals(1800 to 809, at(1)); assertEquals(809 to 599, at(2)); assertEquals(599 to 270, at(3))
    }

    @Test fun fingersComeAndGoFrameByFrame() {
        val h = TouchMath.Hands(); fun abs(c: Int, v: Int) = assertFalse(h.feed(3, c, v))
        fun sync() = assertTrue(h.feed(0, 0, 0))
        abs(0x2f, 0); abs(0x39, 7); abs(0x35, 10); abs(0x36, 20); sync(); assertEquals(setOf(0), h.down.keys); assertFalse(h.clear)
        abs(0x2f, 1); abs(0x39, 8); abs(0x35, 30); abs(0x36, 40); sync(); assertEquals(setOf(0, 1), h.down.keys); assertEquals(30, h.down.getValue(1).x)
        abs(0x2f, 0); abs(0x39, -1); sync(); assertEquals(setOf(1), h.down.keys); abs(0x2f, 1); abs(0x39, -1); sync(); assertTrue(h.clear)
        // 开始读之前就按着的：等它离开才算干净
        abs(0x35, 5); sync(); assertTrue(h.down.isEmpty()); assertFalse(h.clear); abs(0x39, -1); sync(); assertTrue(h.clear)
        // 悬在上面、还没碰到
        abs(0x39, 4); abs(0x3a, 0); sync(); assertTrue(h.down.isEmpty()); abs(0x3a, 40); sync(); assertEquals(setOf(1), h.down.keys); abs(0x39, -1); sync(); assertTrue(h.clear)
        TouchMath.Hands(3).let { it.feed(3, 0x39, 5); it.feed(0, 0, 0); assertEquals(setOf(3), it.down.keys) }
        // 漏了事件：全部当作松开
        abs(0x39, 9); abs(0x35, 1); sync(); assertTrue(h.feed(0, 3, 0)); assertTrue(h.down.isEmpty())
    }

    @Test fun twoSourcesBecomeOneStream() {
        val m = TouchMath.Merge(); fun hand(vararg p: Pair<Int, P>) = m.set("hand", mapOf(*p))
        fun plug(vararg p: Pair<Int, P>) = m.set("plugin", mapOf(*p))
        hand(0 to P(1f, 1f)).single().let { assertEquals(Act.DOWN, it.act); assertTrue(it.first) }
        plug(0 to P(9f, 9f)).single().let { assertEquals(Act.DOWN, it.act); assertFalse(it.first); assertEquals(1, it.index); assertEquals(2, it.all.size) }
        assertTrue(plug(0 to P(9f, 9f)).isEmpty())
        hand(0 to P(2f, 2f)).single().let { assertEquals(Act.MOVE, it.act); assertEquals(listOf(0 to P(2f, 2f), 1 to P(9f, 9f)), it.all) }
        // 先按下的先松开，剩下那根不受影响；空出来的编号给下一根用
        hand().single().let { assertEquals(Act.UP, it.act); assertEquals(0, it.index); assertEquals(2, it.all.size) }
        hand(3 to P(5f, 5f)).single().let { assertEquals(Act.DOWN, it.act); assertEquals(0, it.who) }
        plug().single().let { assertEquals(Act.UP, it.act); assertEquals(1, it.index) }
        assertEquals(Act.CANCEL, m.drop().single().act); assertTrue(m.empty); assertTrue(m.drop().isEmpty())
        hand(0 to P(1f, 1f)); hand().single().let { assertEquals(Act.UP, it.act); assertTrue(it.first) }
    }
}
