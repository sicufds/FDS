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

    /** 荣耀、华为的 input_mt_wrapper：没有 ABS_MT_SLOT，每一帧全部重说。 */
    private val honor = """add device 1: /dev/input/event4
  name:     "huawei,ts_pen"
  events:
    ABS (0003): ABS_X                 : value 0, min 0, max 1, fuzz 0, flat 0, resolution 0
  input props:
    INPUT_PROP_DIRECT
add device 2: /dev/input/event3
  name:     "input_mt_wrapper"
  events:
    KEY (0001): KEY_F1                BTN_TOOL_FINGER       BTN_TOUCH
    ABS (0003): ABS_X                 : value 0, min 0, max 1079, fuzz 0, flat 0, resolution 0
                ABS_MT_TOUCH_MAJOR    : value 0, min 0, max 1, fuzz 0, flat 0, resolution 0
                ABS_MT_POSITION_X     : value 0, min 0, max 1079, fuzz 0, flat 0, resolution 0
                ABS_MT_POSITION_Y     : value 0, min 0, max 2339, fuzz 0, flat 0, resolution 0
                ABS_MT_TRACKING_ID    : value 0, min 0, max 9, fuzz 0, flat 0, resolution 0
                ABS_MT_PRESSURE       : value 0, min 0, max 100, fuzz 0, flat 0, resolution 0
  input props:
    INPUT_PROP_DIRECT
"""
    @Test fun aScreenThatRepeatsEveryFingerIsFoundToo() {
        val p = TouchMath.panels(honor).single(); assertEquals(TouchMath.Panel("/dev/input/event3", 0, 1079, 0, 2339, 0, TouchMath.Way.FRAMES_ID), p); assertTrue(p.reader() is TouchMath.Frames)
        assertEquals(TouchMath.Way.FRAMES, TouchMath.panels(honor.replace("ABS_MT_TRACKING_ID ", "ABS_MT_BLOB_ID ")).single().way)
        assertTrue(TouchMath.panels(honor.replace("BTN_TOUCH", "BTN_TOUCH*")).single().held); assertEquals("不写明的也算", 1, TouchMath.panels(honor.replace("INPUT_PROP_DIRECT", "<none>")).size)
        assertTrue("触摸板不算", TouchMath.panels(honor.replace("INPUT_PROP_DIRECT", "INPUT_PROP_POINTER")).isEmpty())
        // 接了手柄一类的 Type B 设备时，手机自己的屏幕不能漏；没写明的不混进来
        assertEquals(listOf(TouchMath.Way.SLOTS, TouchMath.Way.FRAMES_ID), TouchMath.panels(list + honor).map { it.way }); assertEquals(1, TouchMath.panels(list + honor.replace("INPUT_PROP_DIRECT", "<none>")).size)
        TouchMath.caps(honor)!!.let { assertEquals("input_mt_wrapper", it.name); assertEquals(10, it.most) }; TouchMath.caps(list)!!.let { assertEquals("touchpanel", it.name); assertEquals(10, it.most); assertEquals(TouchMath.Way.SLOTS, it.way) }; assertNull(TouchMath.caps(""))
    }

    /** 一帧：每根手指是 编号、横、竖；编号写空就是不带。 */
    private fun TouchMath.Reader.frame(vararg f: Triple<Int?, Int, Int>, btn: Int? = null): Map<Int, Pair<Int, Int>> {
        for ((id, x, y) in f) { feed(3, 0x35, x); feed(3, 0x36, y); feed(3, 0x3a, 40); if (id != null) feed(3, 0x39, id); assertFalse(feed(0, 2, 0)) }
        if (f.isEmpty()) feed(0, 2, 0); if (btn != null) feed(1, 0x14a, btn); assertTrue(feed(0, 0, 0)); return down.mapValues { it.value.x to it.value.y }
    }

    @Test fun repeatedFingersKeepTheirNumbers() {
        val h = TouchMath.Frames(true); assertTrue(h.clear)
        assertEquals(mapOf(0 to (100 to 500)), h.frame(Triple(0, 100, 500), btn = 1)); assertFalse(h.clear)
        assertEquals(mapOf(0 to (100 to 500), 1 to (900 to 500)), h.frame(Triple(0, 100, 500), Triple(1, 900, 500)))
        // 交叉，说的先后也换了
        assertEquals(mapOf(0 to (510 to 500), 1 to (490 to 500)), h.frame(Triple(1, 490, 500), Triple(0, 510, 500))); assertEquals(mapOf(0 to (900 to 500), 1 to (100 to 500)), h.frame(Triple(1, 100, 500), Triple(0, 900, 500)))
        // 先按下的先抬起，剩下那根编号不变；再按下来的是新手指
        assertEquals(mapOf(1 to (100 to 500)), h.frame(Triple(1, 100, 500))); assertEquals(mapOf(0 to (300 to 300), 1 to (110 to 500)), h.frame(Triple(1, 110, 500), Triple(0, 300, 300)))
        assertTrue(h.frame(btn = 0).isEmpty()); assertTrue(h.clear)
        // 同一帧里一根抬起、另一根按下：不能当成同一根在移动
        h.frame(Triple(3, 10, 10), btn = 1); assertEquals(mapOf(1 to (800 to 800)), h.frame(Triple(4, 800, 800)))
    }

    @Test fun fingersWithoutNumbersAreToldApartByWhereTheyGo() {
        val h = TouchMath.Frames(false); fun f(a: Int, b: Int, swap: Boolean = false) = Triple<Int?, Int, Int>(null, a, 500).let { p -> Triple<Int?, Int, Int>(null, b, 520).let { q -> if (swap) h.frame(q, p) else h.frame(p, q) } }
        f(100, 900); for (n in 1..20) { val at = f(100 + n * 40, 900 - n * 40, n % 2 == 0); assertEquals("$n", mapOf(0 to (100 + n * 40 to 500), 1 to (900 - n * 40 to 520)), at) }
        assertEquals(setOf(1), h.frame(Triple(null, 95, 520)).keys); assertTrue(h.frame().isEmpty())
    }

    @Test fun repeatedFramesFollowTheSystemsRules() {
        val h = TouchMath.Frames(true)
        h.feed(3, 0x35, 5); h.feed(3, 0x36, 6); h.feed(3, 0x39, 0); assertTrue("最后一根后面没有隔开的也算", h.feed(0, 0, 0)); assertEquals(1, h.down.size)
        h.feed(3, 0x35, 5); h.feed(3, 0x36, 6); h.feed(3, 0x39, 0); h.feed(3, 0x3a, 0); h.feed(0, 2, 0); h.feed(0, 0, 0); assertTrue("压力是 0 就是没碰到", h.down.isEmpty())
        h.frame(Triple(0, 5, 5), btn = 1); assertTrue("说了没碰着就是抬起", h.frame(Triple(0, 5, 5), btn = 0).isEmpty())
        // 漏了事件：全部当作松开，剩下的半帧不听，下一帧照常
        h.frame(Triple(0, 5, 5), btn = 1); assertTrue(h.feed(0, 3, 0)); assertTrue(h.down.isEmpty()); h.feed(3, 0x35, 9); h.feed(0, 2, 0); assertFalse(h.feed(0, 0, 0)); assertEquals(1, h.frame(Triple(0, 7, 7)).size)
        // 开始读之前就按着的，要等它离开
        val late = TouchMath.Frames(true, held = true); assertFalse(late.clear); late.frame(Triple(0, 1, 1)); assertFalse(late.clear); late.frame(btn = 0); assertTrue(late.clear)
    }

    /** 真人两根、插件两根，一起按下、移动、交叉、分别抬起：谁也不打断谁。 */
    @Test fun twoHandsAndTwoPluginFingersOnARepeatingScreen() {
        val h = TouchMath.Frames(true); val m = TouchMath.Merge(); val all = ArrayList<TouchMath.Merge.Step>(); val on = HashMap<Int, P>()
        fun take(l: List<TouchMath.Merge.Step>) { for (s in l) { all.add(s); when (s.act) { Act.DOWN -> assertNull(on.put(s.who, s.all.first { it.first == s.who }.second)); Act.UP -> assertNotNull(on.remove(s.who)); Act.MOVE -> s.all.forEach { (i, p) -> assertTrue(i in on); on[i] = p }; Act.CANCEL -> fail() } } }
        fun hand(vararg f: Triple<Int?, Int, Int>) = take(m.set("hand0", h.frame(*f).mapValues { P(it.value.first.toFloat(), it.value.second.toFloat()) }))
        fun plug(vararg p: Pair<Int, P>) = take(m.set("plugin", mapOf(*p)))
        hand(Triple(0, 100, 100)); plug(0 to P(500f, 900f), 1 to P(700f, 900f)); hand(Triple(0, 100, 100), Triple(1, 400, 100)); assertEquals(4, on.size); val a = on.entries.first { it.value == P(100f, 100f) }.key; val b = on.entries.first { it.value == P(400f, 100f) }.key
        hand(Triple(1, 100, 100), Triple(0, 400, 100)); assertEquals(P(400f, 100f), on[a]); assertEquals(P(100f, 100f), on[b]); plug(0 to P(520f, 900f), 1 to P(720f, 900f))
        hand(Triple(1, 100, 110)); assertFalse(a in on); assertEquals(P(100f, 110f), on[b]); assertEquals(3, on.size); plug(1 to P(720f, 950f)); assertEquals(2, on.size); assertEquals(P(100f, 110f), on[b]); hand(); plug(); assertTrue(on.isEmpty())
        assertEquals(4, all.count { it.act == Act.DOWN }); assertEquals(4, all.count { it.act == Act.UP })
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
