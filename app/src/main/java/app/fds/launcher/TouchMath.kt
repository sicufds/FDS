package app.fds.launcher

/** 真实手指和插件手指的纯计算部分：读触摸屏的原始数据、换算成屏幕位置、合成一条触摸流。不碰手机，可以单独测试。 */
internal object TouchMath {
    /** 屏幕坐标里的一根手指。 */
    data class P(val x: Float, val y: Float)
    /** 触摸屏的一个设备：原始坐标的范围。slot：它现在正说到第几根手指，不变时不会再说一遍。 */
    data class Panel(val path: String, val x0: Int, val x1: Int, val y0: Int, val y1: Int, val slot: Int = 0) {
        /** w、h：竖着拿时屏幕多大；turn：现在转了几个 90 度。 */
        fun at(x: Int, y: Int, w: Int, h: Int, turn: Int): P {
            val a = (x - x0).toFloat() * w / (x1 - x0 + 1); val b = (y - y0).toFloat() * h / (y1 - y0 + 1)
            return when (turn) { 1 -> P(b, w - 1 - a); 2 -> P(w - 1 - a, h - 1 - b); 3 -> P(h - 1 - b, a); else -> P(a, b) }
        }
    }

    private fun devices(text: String) = text.split(Regex("(?m)^add device ")).drop(1)
    /** 从 getevent -pl 的输出里挑出触摸屏：能分清几根手指的。触摸板不算（写了「直接按在屏幕上」的除外，有的触摸屏两样都写）；有写明的，就只要那些。 */
    fun panels(text: String): List<Panel> = devices(text).filter { "INPUT_PROP_DIRECT" in it || "INPUT_PROP_POINTER" !in it }.let { l -> l.filter { "INPUT_PROP_DIRECT" in it && "ABS_MT_SLOT" in it }.ifEmpty { l } }.mapNotNull { d ->
        val path = Regex("^\\d+: (/dev/input/event\\d+)").find(d)?.groupValues?.get(1) ?: return@mapNotNull null
        fun range(n: String) = Regex("$n\\s*: value -?\\d+, min (-?\\d+), max (-?\\d+)").find(d)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() }?.takeIf { it.second > it.first }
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
            touch.isNotEmpty() -> "有触摸屏，但 FDS 认不出它的写法，请把这句话发给开发者：" + touch.take(3).joinToString("；") { d ->
                name(d) + " 缺 " + listOf("ABS_MT_SLOT", "ABS_MT_TRACKING_ID", "ABS_MT_POSITION_Y").filter { it !in d }.joinToString("、").ifEmpty { "范围" } + (if ("INPUT_PROP_POINTER" in d) "，标成了触摸板" else "") }
            refused > 0 || all.isEmpty() -> "这台手机的系统不让高级权限读触摸屏（能看到 ${all.size} 个输入设备，被拒绝 $refused 个）"
            else -> "没有找到触摸屏，只看到：" + all.take(6).joinToString("、", transform = ::name)
        }
    }

    /** 一块触摸屏上现在有哪些手指。喂原始事件，凑成完整一帧时返回 true。 */
    class Hands(private var slot: Int = 0) {
        /** press：压力是 0 就是悬在上面、没有碰到，系统也这么算。不报压力的屏幕一直当作碰到。 */
        class F(var x: Int = 0, var y: Int = 0, var on: Boolean = false, var press: Int = 1)
        val slots = java.util.TreeMap<Int, F>()
        /** 开始读之前就按着的手指：不知道它的来历，要等它离开。 */
        var unknown = false; private set
        fun feed(type: Int, code: Int, value: Int): Boolean {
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
        val down get() = slots.filterValues { it.on && it.press > 0 }
        val clear get() = !unknown && down.isEmpty()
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
