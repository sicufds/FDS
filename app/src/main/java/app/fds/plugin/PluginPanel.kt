package app.fds.plugin

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import app.fds.Skin
import kotlinx.serialization.json.*

/**
 * 插件在浮窗里的界面：文字、按钮、开关、滑块、单选。插件只说要放什么，画和点都在这边；
 * 点击只认用户的手（见 [FloatShell]），智能体看不到也点不了。样子固定用 FDS 的，插件冒充不了系统或 FDS 的弹窗。
 */
internal class PluginPanel {
    enum class Kind { TEXT, BUTTON, SWITCH, SLIDER, CHOICE, ROW }
    class Item(val kind: Kind, val id: String, text: String, value: JsonPrimitive, val from: Double, val to: Double, val step: Double, val options: List<String>, val items: List<Item>, val big: Boolean, val main: Boolean, val color: Int?) {
        @Volatile var text = text; internal set
        @Volatile var value = value; internal set
        @Volatile var off = false; internal set
        /** 插件要知道按下和松开，不只是点了一下。 */
        @Volatile var press = false; internal set
    }
    class Bad(message: String) : Exception(message)
    companion object {
    private const val MAX = 40; private const val ROW = 4; private const val TEXT = 500

    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.n(k: String) = (this[k] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }

    /** 只解析，不碰界面。写错了抛出说明。 */
    fun parse(list: JsonArray): List<Item> {
        val ids = HashSet<String>(); var count = 0
        fun one(e: JsonElement, inside: Boolean): Item {
            val o = e as? JsonObject ?: throw Bad("界面写成清单，例如 [{ type: \"button\", id: \"go\", text: \"开始\" }]")
            if (++count > MAX) throw Bad("界面最多包含 $MAX 个元素")
            val kind = Kind.values().firstOrNull { it.name.equals(o.s("type"), true) } ?: throw Bad("不支持「${o.s("type").take(20)}」类型。可用 text、button、switch、slider、choice、row")
            val id = o.s("id").take(60)
            if (kind != Kind.TEXT && kind != Kind.ROW && id.isEmpty()) throw Bad("${o.s("type")} 必须写明 id，用于识别点击对象")
            if (id.isNotEmpty() && !ids.add(id)) throw Bad("id「$id」用了两次")
            val items = if (kind != Kind.ROW) emptyList() else { if (inside) throw Bad("row 里面不能再放 row"); (o["items"] as? JsonArray).orEmpty().map { one(it, true) }.also { l -> if (l.size !in 1..ROW) throw Bad("一行放 1 到 $ROW 样"); if (l.any { it.kind == Kind.SLIDER || it.kind == Kind.CHOICE }) throw Bad("滑块和单选需单独占一行") } }
            val options = (o["options"] as? JsonArray).orEmpty().map { (it as? JsonPrimitive)?.contentOrNull.orEmpty().take(20) }
            if (kind == Kind.CHOICE && (options.size !in 2..8 || options.any { it.isEmpty() } || options.toSet().size != options.size)) throw Bad("choice 的 options 写 2 到 8 个不同的选项")
            val from = o.n("min") ?: 0.0; val to = o.n("max") ?: 100.0; val step = o.n("step") ?: if (to - from <= 2) 0.01 else 1.0
            if (kind == Kind.SLIDER && (to <= from || step <= 0 || (to - from) / step > 10_000)) throw Bad("滑块的 min 要比 max 小，step 要大于 0")
            val v = when (kind) { Kind.SWITCH -> JsonPrimitive((o["value"] as? JsonPrimitive)?.booleanOrNull == true); Kind.SLIDER -> JsonPrimitive(snap(o.n("value") ?: from, from, to, step))
                Kind.CHOICE -> JsonPrimitive(o.s("value").takeIf { it in options } ?: options[0]); else -> JsonPrimitive("") }
            return Item(kind, id, o.s("text").take(TEXT), v, from, to, step, options, items, o.s("size") == "big", (o["main"] as? JsonPrimitive)?.booleanOrNull == true, o.s("color").takeIf { it.isNotEmpty() }?.let { LiveDesk.colour(it) or (0xFF shl 24) })
        }
        return list.map { one(it, false) }.also { if (it.isEmpty()) throw Bad("界面是空的") }
    }
    /** 落在最近的一格上，并去掉小数的零头。 */
    fun snap(v: Double, from: Double, to: Double, step: Double): Double = Math.round((from + Math.round((v.coerceIn(from, to) - from) / step) * step).coerceAtMost(to) * 1e6) / 1e6
    fun show(v: Double) = if (v == Math.rint(v)) v.toLong().toString() else java.math.BigDecimal(v.toString()).stripTrailingZeros().toPlainString()

    private val ui by lazy { Handler(Looper.getMainLooper()) }
    }

    // ---- 现在的界面，一次运行一份 ----

    /** 空 = 没有界面。换一套就是换一个新的清单。 */
    @Volatile var now: List<Item>? = null
        private set
    @Volatile private var tell: ((String, JsonPrimitive) -> Unit)? = null
    private val views = HashMap<String, () -> Unit>()
    private fun all() = now.orEmpty().flatMap { listOf(it) + it.items }

    fun open(list: JsonArray, on: (String, JsonPrimitive) -> Unit): JsonObject { val l = parse(list); now = l; tell = on; return JsonObject(all().filter { it.id.isNotEmpty() && it.kind in setOf(Kind.SWITCH, Kind.SLIDER, Kind.CHOICE) }.associate { it.id to it.value }) }
    fun close() { now = null; tell = null; ui.post { views.clear() } }

    /** 改一样东西的文字、值，或者让它点不了。改得很勤时只画最后一次。 */
    fun set(o: JsonObject) {
        val i = all().firstOrNull { it.id == o.s("id") } ?: throw Bad("界面中没有 id 为「${o.s("id").take(60)}」的元素")
        o["text"]?.let { i.text = (it as? JsonPrimitive)?.contentOrNull.orEmpty().take(TEXT) }
        (o["value"] as? JsonPrimitive)?.let { v -> when (i.kind) { Kind.SWITCH -> v.booleanOrNull?.let { b -> i.value = JsonPrimitive(b) }; Kind.SLIDER -> v.doubleOrNull?.takeIf { it.isFinite() }?.let { d -> i.value = JsonPrimitive(snap(d, i.from, i.to, i.step)) }
            Kind.CHOICE -> if (v.contentOrNull in i.options) i.value = v; else -> {} } }
        if (o["press"] != null) { i.press = true; return }
        (o["off"] as? JsonPrimitive)?.booleanOrNull?.let { i.off = it }
        if (synchronized(dirty) { dirty.add(i.id) && dirty.size == 1 }) ui.postDelayed({ val l = synchronized(dirty) { dirty.toList().also { dirty.clear() } }; for (id in l) views[id]?.invoke() }, 16)
    }
    private val dirty = LinkedHashSet<String>()
    private fun hit(i: Item, v: JsonPrimitive) { if (!i.off) { if (i.kind != Kind.BUTTON) i.value = v; tell?.invoke(i.id, v) } }

    /** 按钮的按下和松开。手滑出去、按钮没了、浮窗收起来，也都算松开：按下之后一定有一次松开。 */
    @Suppress("ClickableViewAccessibility")
    private fun feel(v: View, i: Item) {
        var finger = 0; val slop = android.view.ViewConfiguration.get(v.context).scaledTouchSlop
        var on = false; fun up() { if (on) { on = false; tell?.invoke(i.id, JsonPrimitive("up")) } }
        v.setOnTouchListener { _, e -> when (e.actionMasked) {
            // 按住时手会轻微移动，别让外面的滚动和拖动把它抢走
            android.view.MotionEvent.ACTION_DOWN -> if (i.press && !i.off) { on = true; finger = e.getPointerId(0); v.parent?.requestDisallowInterceptTouchEvent(true); tell?.invoke(i.id, JsonPrimitive("down")) }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> up()
            // 按下的那根手指滑出按钮就算松开，不等它抬起；滑回来也不重新按下
            android.view.MotionEvent.ACTION_POINTER_UP -> if (e.getPointerId(e.actionIndex) == finger) up()
            android.view.MotionEvent.ACTION_MOVE -> if (on) { val k = e.findPointerIndex(finger); if (k < 0 || outside(e.getX(k), e.getY(k), v.width, v.height, slop)) up() }
        }; false }
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener { override fun onViewAttachedToWindow(x: View) {}; override fun onViewDetachedFromWindow(x: View) = up() })
    }

    /** 画出来。只在界面线程调用。 */
    fun view(c: Context, list: List<Item>): View {
        views.clear(); val s = Skin.of(c); val d = c.resources.displayMetrics.density; fun dp(v: Int) = (v * d).toInt()
        fun label(size: Float, bold: Boolean = false) = TextView(c).apply { textSize = size; setTextColor(s.ink); if (bold) typeface = Typeface.create(Typeface.DEFAULT, 600, false) }
        fun shape(fill: Int?, edge: Int?) = GradientDrawable().apply { cornerRadius = 12 * d; if (fill != null) setColor(fill); if (edge != null) setStroke(dp(1), edge) }
        fun faint(v: View, off: Boolean) { v.alpha = if (off) 0.4f else 1f; v.isEnabled = !off }
        fun keep(i: Item, f: () -> Unit) { f(); if (i.id.isNotEmpty()) views[i.id] = f }
        fun draw(i: Item): View = when (i.kind) {
            Kind.TEXT -> label(if (i.big) 22f else 15f, i.big).also { v -> i.color?.let(v::setTextColor); keep(i) { v.text = i.text } }
            Kind.BUTTON -> label(15f, true).also { v -> v.gravity = Gravity.CENTER; v.minHeight = dp(48); v.maxLines = 2; v.ellipsize = TextUtils.TruncateAt.END; v.setPadding(dp(8), dp(6), dp(8), dp(6))
                v.setTextColor(if (i.main) s.onPrimary else s.primary); v.background = if (i.main) shape(s.primary, null) else shape(null, s.outline)
                v.setOnClickListener { hit(i, JsonPrimitive(true)) }; feel(v, i); keep(i) { v.text = i.text.ifEmpty { i.id }; faint(v, i.off) } }
            Kind.SWITCH -> { var mute = false; Switch(c).also { v -> v.textSize = 15f; v.setTextColor(s.ink); v.minHeight = dp(48)
                val on = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()); v.thumbTintList = ColorStateList(on, intArrayOf(s.primary, s.muted)); v.trackTintList = ColorStateList(on, intArrayOf(s.primary and 0xFFFFFF or (0x80 shl 24), s.outline))
                v.setOnCheckedChangeListener { _, b -> if (!mute) hit(i, JsonPrimitive(b)) }; keep(i) { mute = true; v.text = i.text.ifEmpty { i.id }; v.isChecked = i.value.boolean; mute = false; faint(v, i.off) } } }
            Kind.SLIDER -> LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(4), 0, dp(4))
                val name = label(15f); val bar = SeekBar(c).apply { max = Math.round((i.to - i.from) / i.step).toInt(); minimumHeight = dp(40); progressTintList = ColorStateList.valueOf(s.primary); thumbTintList = ColorStateList.valueOf(s.primary) }
                fun title() { name.text = i.text.ifEmpty { i.id } + "：" + show(i.value.double) }
                bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener { override fun onStartTrackingTouch(b: SeekBar) {}; override fun onStopTrackingTouch(b: SeekBar) {}
                    override fun onProgressChanged(b: SeekBar, p: Int, mine: Boolean) { if (mine) { hit(i, JsonPrimitive(snap(i.from + p * i.step, i.from, i.to, i.step))); title() } } })
                addView(name); addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                keep(i) { title(); if (!bar.isPressed) bar.progress = Math.round((i.value.double - i.from) / i.step).toInt(); faint(bar, i.off) } }
            Kind.CHOICE -> LinearLayout(c).apply { orientation = LinearLayout.VERTICAL
                if (i.text.isNotEmpty()) addView(label(15f).also { it.text = i.text; it.setPadding(0, 0, 0, dp(6)) })
                val chips = i.options.map { o -> label(14f, true).apply { text = o; gravity = Gravity.CENTER; minHeight = dp(44); maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(4), 0, dp(4), 0) } }
                fun paint() = chips.forEachIndexed { n, v -> val on = i.options[n] == i.value.content; v.background = shape(if (on) s.primary else null, if (on) null else s.outline); v.setTextColor(if (on) s.onPrimary else s.ink); faint(v, i.off) }
                chips.forEachIndexed { n, v -> v.setOnClickListener { hit(i, JsonPrimitive(i.options[n])); paint() } }
                for (row in chips.chunked(if (chips.size == 4) 2 else 3)) addView(LinearLayout(c).apply { row.forEachIndexed { n, v -> addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (n > 0) marginStart = dp(8) }) } },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
                keep(i) { paint() } }
            Kind.ROW -> LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL; i.items.forEachIndexed { n, x -> addView(draw(x), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (n > 0) marginStart = dp(8) }) } }
        }
        return LinearLayout(c).apply { orientation = LinearLayout.VERTICAL
            list.forEachIndexed { n, i -> addView(draw(i), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { if (n > 0) topMargin = dp(8) }) } }
    }
}

/** 手指离开按钮的范围了没有。留一点余地，边上轻微晃动不算。 */
internal fun outside(x: Float, y: Float, w: Int, h: Int, slop: Int) = x < -slop || y < -slop || x > w + slop || y > h + slop
