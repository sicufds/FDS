package app.fds.launcher

/** 真实手指和插件手指的纯计算部分：读触摸屏的原始数据、换算成屏幕位置、合成一条触摸流。不碰手机，可以单独测试。 */
internal object TouchMath {
    /** 屏幕坐标里的一根手指。 */
    data class P(val x: Float, val y: Float)
    /** 触摸屏的一个设备：原始坐标的范围。slot：它现在正说到第几根手指，不变时不会再说一遍。 */
    data class Panel(val path: String, val x0: Int, val x1: Int, val y0: Int, val y1: Int, val slot: Int = 0, val way: Way = Way.SLOTS, val held: Boolean = false) {
        fun reader(): Reader = if (way == Way.SLOTS) Hands(slot) else Frames(way == Way.FRAMES_ID, held)
        /** w、h：竖着拿时屏幕多大；turn：现在转了几个 90 度。 */
        fun at(x: Int, y: Int, w: Int, h: Int, turn: Int): P {
            val a = (x - x0).toFloat() * w / (x1 - x0 + 1); val b = (y - y0).toFloat() * h / (y1 - y0 + 1)
            return when (turn) { 1 -> P(b, w - 1 - a); 2 -> P(w - 1 - a, h - 1 - b); 3 -> P(h - 1 - b, a); else -> P(a, b) }
        }
    }

    /**
     * 触摸屏说话的方式。SLOTS（Type B）：每根手指占一个位置，只说变了的。FRAMES（Type A）：每一帧把按着的手指全部重说一遍，用 SYN_MT_REPORT 隔开，
     * 没说到的就是抬起了；华为、荣耀的 input_mt_wrapper 是这样。FRAMES_ID 会带手指编号，FRAMES 不带，只能按位置认。
     */
    enum class Way { SLOTS, FRAMES_ID, FRAMES }

    private fun devices(text: String) = text.split(Regex("(?m)^add device ")).drop(1)
    /** 从 getevent -pl 的输出里挑出触摸屏。两种方式都认；没写明「直接按在屏幕上」的 Type A，只在一块别的都没有时才算。 */
    fun panels(text: String): List<Panel> { val b = slotted(text); val a = framed(text); return b + a.filter { it.second }.map { it.first }.ifEmpty { if (b.isEmpty()) a.map { it.first } else emptyList() } }
    private fun framed(text: String): List<Pair<Panel, Boolean>> = devices(text).filter { "ABS_MT_SLOT" !in it && ("INPUT_PROP_DIRECT" in it || "INPUT_PROP_POINTER" !in it) }.mapNotNull { d ->
        val path = Regex("^\\d+: (/dev/input/event\\d+)").find(d)?.groupValues?.get(1) ?: return@mapNotNull null
        val x = range(d, "ABS_MT_POSITION_X") ?: return@mapNotNull null; val y = range(d, "ABS_MT_POSITION_Y") ?: return@mapNotNull null
        Panel(path, x.first, x.second, y.first, y.second, 0, if ("ABS_MT_TRACKING_ID" in d) Way.FRAMES_ID else Way.FRAMES, "BTN_TOUCH*" in d) to ("INPUT_PROP_DIRECT" in d) }
    private fun range(d: String, n: String) = Regex("$n\\s*: value -?\\d+, min (-?\\d+), max (-?\\d+)").find(d)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }?.takeIf { it.second > it.first }

    /** 给插件看的：触摸屏叫什么、怎么说话、最多几根手指（0 = 没写明）。 */
    class Caps(val name: String, val way: Way, val most: Int)
    fun caps(text: String): Caps? { val p = panels(text).firstOrNull() ?: return null; val d = devices(text).first { Regex("^\\d+: ${Regex.escape(p.path)}\\b").containsMatchIn(it) }
        return Caps(Regex("name:\\s*\"([^\"]*)\"").find(d)?.groupValues?.get(1).orEmpty().take(40), p.way, (range(d, if (p.way == Way.SLOTS) "ABS_MT_SLOT" else "ABS_MT_TRACKING_ID")?.let { it.second + 1 } ?: 0).takeIf { it in 1..32 } ?: 0) }

    /** Type B：能分清几根手指的。触摸板不算（写了「直接按在屏幕上」的除外，有的触摸屏两样都写）；有写明的，就只要那些。 */
    private fun slotted(text: String): List<Panel> = devices(text).filter { "INPUT_PROP_DIRECT" in it || "INPUT_PROP_POINTER" !in it }.let { l -> l.filter { "INPUT_PROP_DIRECT" in it && "ABS_MT_SLOT" in it }.ifEmpty { l } }.mapNotNull { d ->
        val path = Regex("^\\d+: (/dev/input/event\\d+)").find(d)?.groupValues?.get(1) ?: return@mapNotNull null
        fun range(n: String) = range(d, n)
        if (range("ABS_MT_SLOT") == null || !Regex("ABS_MT_TRACKING_ID").containsMatchIn(d)) return@mapNotNull null
        val x = range("ABS_MT_POSITION_X") ?: return@mapNotNull null; val y = range("ABS_MT_POSITION_Y") ?: return@mapNotNull null
        Panel(path, x.first, x.second, y.first, y.second, Regex("ABS_MT_SLOT\\s*: value (\\d+)").find(d)?.groupValues?.get(1)?.toInt() ?: 0)
    }

    /** 一块触摸屏都没用上时，说清是哪一种原因：系统拒绝，还是认不出写法。text 是 getevent -pl 的输出，shut 是认出了但打不开的报错。 */
    fun why(text: String, shut: List<String>): String {
        val all = devices(text); val refused = Regex("(?m)^could not open ").findAll(text).count(); val touch = all.filter { "ABS_MT_POSITION_X" in it }
        fun name(d: String) = Regex("name:\\s*\"([^\"]*)\"").find(d)?.groupValues?.get(1).orEmpty().ifEmpty { "没有名字" }.take(30)
        return when {
            shut.isNotEmpty() -> "认出了触摸屏，但系统不让高级权限打开它（${shut.first().take(80)}）"
            touch.isNotEmpty() -> "检测到触摸屏，但 FDS 无法识别其数据格式，请将以下信息发送给开发者：" + touch.take(3).joinToString("；") { d ->
                name(d) + " 缺 " + listOf("ABS_MT_SLOT", "ABS_MT_TRACKING_ID", "ABS_MT_POSITION_Y").filter { it !in d }.joinToString("、").ifEmpty { "范围" } + (if ("INPUT_PROP_POINTER" in d) "，标成了触摸板" else "") }
            refused > 0 || all.isEmpty() -> "本机的系统不让高级权限读触摸屏（能看到 ${all.size} 个输入设备，被拒绝 $refused 个）"
            else -> "未找到触摸屏，只看到：" + all.take(6).joinToString("、", transform = ::name)
        }
    }

    /** press：压力是 0 就是悬在上面、没有碰到，系统也这么算。不报压力的屏幕一直当作碰到。 */
    class F(var x: Int = 0, var y: Int = 0, var on: Boolean = false, var press: Int = 1)
    /** 一块触摸屏上现在有哪些手指。喂原始事件，凑成完整一帧时返回 true。down 的编号从按下到抬起不变。 */
    interface Reader { fun feed(type: Int, code: Int, value: Int): Boolean; val down: Map<Int, F>; /** 确定没有手指按着。 */ val clear: Boolean }

    /** Type A。编号由这里发：同一根手指一直用同一个；刚空出来的编号，这一帧里不给别的手指，免得抬起和按下被看成移动。 */
    class Frames(private val ids: Boolean, held: Boolean = false) : Reader {
        private class One(val f: F, val id: Int, var dx: Int = 0, var dy: Int = 0)
        private var on: Map<Int, One> = emptyMap()
        private val now = ArrayList<One>(); private var x: Int? = null; private var y: Int? = null; private var id = 0; private var said = false; private var press = 1
        /** up：屏幕说过没有手指碰着。lost：漏了事件，等下一帧开头再听。 */
        private var up = false; private var lost = false; private var full = false; private var unknown = held
        override val down get() = on.mapValues { it.value.f }
        override val clear get() = !unknown && on.isEmpty()
        private fun one() { val a = x; val b = y; if (a != null && b != null && press > 0 && (!said || id >= 0) && now.size < 16) now.add(One(F(a, b, true, press), if (ids && said) id else -1)); x = null; y = null; id = 0; said = false; press = 1 }

        override fun feed(type: Int, code: Int, value: Int): Boolean {
            when (type) {
                3 -> when (code) { 0x35 -> x = value; 0x36 -> y = value; 0x39 -> { id = value; said = true }; 0x3a -> press = value }
                1 -> if (code == 0x14a) up = value == 0
                0 -> when (code) {
                    2 -> one()
                    3 -> { one(); now.clear(); on = emptyMap(); lost = true; return true }
                    // 最后一根后面没有隔开的，也算
                    0 -> { one(); val l = now.toList(); now.clear(); if (lost) { lost = false; return false }
                        match(if (up) emptyList() else l)
                        // 半路开始读，第一帧可能只听到后半截；之后每一帧都是全的
                        if (full || up) unknown = false; full = true; return true }
                }
            }
            return false
        }

        private fun match(l: List<One>) {
            val next = java.util.TreeMap<Int, One>(); val left = ArrayList<One>()
            fun keep(n: Int, c: One) { val o = on.getValue(n); c.dx = c.f.x - o.f.x; c.dy = c.f.y - o.f.y; next[n] = c }
            for (c in l) { val n = if (c.id < 0) null else on.entries.firstOrNull { it.value.id == c.id && it.key !in next }?.key; if (n != null) keep(n, c) else left.add(c) }
            // 没有编号的按位置认：顺着刚才的方向，离得最近的先配，两根手指交叉时不会互换
            val blind = left.filter { it.id < 0 }; val old = on.filter { it.key !in next && it.value.id < 0 }
            for ((_, n, c) in old.flatMap { (n, o) -> blind.map { c -> Triple(far(c.f.x - o.f.x - o.dx) + far(c.f.y - o.f.y - o.dy), n, c) } }.sortedBy { it.first }) if (n !in next && c in left) { keep(n, c); left.remove(c) }
            for (c in left) next[generateSequence(0) { it + 1 }.first { it !in on && it !in next }] = c
            on = next
        }
        private fun far(a: Int) = a.toLong() * a
    }

    /** Type B。 */
    class Hands(private var slot: Int = 0) : Reader {
        val slots = java.util.TreeMap<Int, F>()
        /** 开始读之前就按着的手指：不知道它的来历，要等它离开。 */
        var unknown = false; private set
        override fun feed(type: Int, code: Int, value: Int): Boolean {
            when (type) {
                3 -> when (code) {
                    0x2f -> slot = value
                    0x39 -> { val f = slots.getOrPut(slot) { F() }; f.on = value >= 0; if (value < 0) unknown = false }
                    0x35 -> { val f = slots.getOrPut(slot) { F() }; f.x = value; if (!f.on) unknown = true }
                    0x36 -> { val f = slots.getOrPut(slot) { F() }; f.y = value; if (!f.on) unknown = true }
                    0x3a -> slots.getOrPut(slot) { F() }.press = value
                }
                1 -> if (code == 0x14a && value == 0) unknown = false
                0 -> { if (code == 3) { slots.values.forEach { it.on = false } }; return code == 0 || code == 3 }
            }
            return false
        }
        override val down get() = slots.filterValues { it.on && it.press > 0 }
        override val clear get() = !unknown && down.isEmpty()
    }

    /** 合成一条触摸流：同一时刻只有一组手指，谁按下、谁松开、谁移动，都写成系统认得的样子。 */
    class Merge {
        enum class Act { DOWN, UP, MOVE, CANCEL }
        /** who：这一步是哪根手指。all：这一步里所有还算在内的手指（松开的那根也在）。first：第一根按下或最后一根松开。 */
        class Step(val act: Act, val who: Int, val all: List<Pair<Int, P>>) { val first get() = all.size == 1; val index get() = all.indexOfFirst { it.first == who } }
        private class One(val id: Int, var at: P)
        private val on = LinkedHashMap<Any, One>()
        val empty get() = on.isEmpty()
        private fun list() = on.values.sortedBy { it.id }.map { it.id to it.at }

        /** group：谁的手指。now：这一方现在全部的手指。返回要依次发出去的步骤。 */
        fun set(group: Any, now: Map<Int, P>): List<Step> {
            val out = ArrayList<Step>(); val mine = on.keys.filter { (it as Pair<*, *>).first == group }
            for (k in mine) if ((k as Pair<*, *>).second !in now) { val f = on.getValue(k); out.add(Step(Act.UP, f.id, list())); on.remove(k) }
            var moved = false
            for (k in on.keys.filter { (it as Pair<*, *>).first == group }) { val f = on.getValue(k); val p = now.getValue((k as Pair<*, *>).second as Int); if (p != f.at) { f.at = p; moved = true } }
            if (moved) out.add(Step(Act.MOVE, -1, list()))
            for ((n, p) in now) if ((group to n) !in on && on.size < 16) { val used = on.values.map { it.id }.toSet(); val id = (0..31).first { it !in used }; on[group to n] = One(id, p); out.add(Step(Act.DOWN, id, list())) }
            return out
        }
        /** 全部作废。 */
        fun drop(): List<Step> { if (on.isEmpty()) return emptyList(); val l = list(); on.clear(); return listOf(Step(Act.CANCEL, -1, l)) }
    }
}
